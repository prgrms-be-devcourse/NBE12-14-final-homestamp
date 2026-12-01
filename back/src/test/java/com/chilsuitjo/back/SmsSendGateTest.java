package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.notification.service.InMemoryRecipientDirectory;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsQuotaCleanup;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 밤 보류와 하루 문자 한도(06 0-1 {@code notice.quiet-hours}·{@code sms.daily.*}, NOTI-1b·9). 실제 작업자·DB로 본다.
 * 시각은 작업자 시계를 지난 날짜로 고정하고, 이 테스트가 넣은 문자 줄만 그 시각으로 옮겨서 다른 테스트의 줄·하루 횟수와 섞이지 않게 한다(날짜마다 한도 줄이 따로 생김).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false",
      "app.sms.send-gate.enabled=true"
    })
@ActiveProfiles("test")
class SmsSendGateTest {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final AtomicInteger DAY = new AtomicInteger();

  @TestConfiguration
  static class RecipientsConfig {
    @Bean
    @Primary
    InMemoryRecipientDirectory testRecipientDirectory() {
      return new InMemoryRecipientDirectory();
    }
  }

  @Autowired private NoticeOutbox noticeOutbox;
  @Autowired private FakeSmsGateway gateway;
  @Autowired private InMemoryRecipientDirectory recipients;
  @Autowired private InviteLinks inviteLinks;
  @Autowired private com.chilsuitjo.back.notification.service.LinkAddresses linkAddresses;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private OutboxRepository outboxRepository;
  @Autowired private NoticeRepository noticeRepository;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private DeliveryPollSchedule deliveryPollSchedule;
  @Autowired private SmsOptOuts smsOptOuts;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private SmsSendGate sendGate;
  @Autowired private io.micrometer.core.instrument.MeterRegistry meters;
  @Autowired private SmsQuotaCleanup quotaCleanup;
  @Autowired private com.chilsuitjo.back.notification.repository.SmsQuotaRepository quotaRepository;
  @Autowired private com.chilsuitjo.back.notification.service.CounterpartReader counterparts;
  @Autowired private com.chilsuitjo.back.notification.service.SendingRecovery recovery;

  private UUID room;
  private UUID party;
  private UUID sender;
  private String phone;
  private LocalDate day;

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM sms_send_hold");
    gateway.reset();
    recipients.reset();
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES ('9999999998', '테스트', '아웃박스동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999998', '한도 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    party = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, status, created_at, version)
        VALUES (?, ?, 'LANDLORD', 'INVITED', CURRENT_TIMESTAMP, 0)
        """,
        party,
        room);
    // 보낸 사람: 맞은편(세입자) 자리의 연결 회원
    sender = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', true, CURRENT_TIMESTAMP, 0)",
        sender);
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, 'TENANT', ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        sender);
    phone = "010" + (10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999));
    recipients.seedRecipient(party, new Recipient.Invitee(phone));
    // 테스트마다 다른 지난 날짜(2020년부터 3일씩): 서비스 전체 한도 줄(sms-total)이 테스트끼리 겹치지 않게. 실제 오늘보다 앞이어야
    // 다른 테스트가 넣은 줄(보낼 시각 = 실제 시각)을 이 작업자가 꺼내지 않는다
    day = LocalDate.of(2020, 1, 1).plusDays(DAY.incrementAndGet() * 3L);
  }

  /** 미뤄 둔 이 테스트의 줄을 끝낸다. 남기면 다른 테스트의 작업자(더 늦은 날짜로 고정)가 보낼 시각이 지난 줄로 먼저 꺼내 그 테스트의 셈을 흐린다. */
  @AfterEach
  void closeHeldRows() {
    // 이 테스트의 날짜(그날과 다음 날)만 쓰는 하루 횟수 줄을 지운다. 지난 날짜라 다른 테스트·실제 발송과 겹치지 않고, 같은 컨테이너를 다시 써도 쌓이지 않는다
    jdbc.update(
        "DELETE FROM rate_counter WHERE window_date IN (?, ?)"
            + " AND counter_key IN ('sms-total', ?, ?, ?)",
        day,
        day.plusDays(1),
        "sms:" + phoneHmacs.phoneHmac(phone),
        "sms-member:" + sender,
        "sms-member-notice:" + sender);
    jdbc.update(
        "UPDATE outbox SET status = 'DONE' WHERE status = 'PENDING' AND dedupe_key IN"
            + " (SELECT 'sms:' || id FROM notice WHERE room_record_id = ?)",
        room);
  }

  @Test
  void 밤에는_보내지_않고_아침_08시로_미루며_실패도_시도도_아니다() {
    UUID notice = enqueueDueAt(kst(22, 0));

    worker(kst(22, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    Map<String, Object> row = outbox(notice);
    assertThat(row).containsEntry("status", "PENDING").containsEntry("attempts", 0);
    assertThat(time(row, "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");
    assertThat(time(notice(notice), "scheduled_for")).isEqualTo(kstNext(8, 0));
    // 밤에는 아무것도 세지 않는다
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isZero();

    worker(kstNext(7, 59)).runOnce();
    assertThat(gateway.sentBatchIds()).doesNotContain(notice);

    worker(kstNext(8, 0)).runOnce();
    assertThat(gateway.sentBatchIds()).contains(notice);
    assertThat(notice(notice)).containsEntry("status", "SENT");
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day.plusDays(1))).isEqualTo(1);
  }

  @Test
  void 미루기를_저장하지_못하면_보내지_않고_SENDING에_남기지_않고_다시_시도로_둔다() {
    UUID notice = enqueueDueAt(kst(22, 0));
    // 미루기 트랜잭션 안의 첫 통지 잠금만 실패시킨다. 그 뒤 결과 저장(다시 시도)은 실제로 간다
    AtomicBoolean failOnce = new AtomicBoolean(true);
    NoticeRepository failingOnce =
        org.mockito.Mockito.mock(
            NoticeRepository.class,
            invocation -> {
              if (invocation.getMethod().getName().equals("findForUpdate")
                  && failOnce.getAndSet(false)) {
                throw new IllegalStateException("미루기 저장 실패");
              }
              try {
                return invocation.getMethod().invoke(noticeRepository, invocation.getArguments());
              } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
              }
            });

    worker(kst(22, 0), 50, "fake", failingOnce).runOnce();

    assertThat(failOnce).isFalse();
    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    // 업체에 넘기지 않은 것이 확실하므로 결과 모름(SENDING)으로 두지 않는다. 결과 저장이 SENDING 줄만 쓰는 판(#501)에서도 같다
    assertThat(outbox(notice)).containsEntry("status", "PENDING").containsEntry("attempts", 1);
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");
    assertThat(count("sms-total", day)).isZero();
  }

  @Test
  void 한도를_세는_동안_복구가_먼저_맞춘_줄은_미루기가_되살리지_않는다() {
    UUID notice = enqueueDueAt(kst(22, 0));
    AtomicBoolean recovered = new AtomicBoolean();
    // 밤 판단 직후(미루기 저장 전) 멈춘 줄 복구가 이 줄을 결과 모름으로 끝낸 경우
    NoticeRepository recoverFirst =
        org.mockito.Mockito.mock(
            NoticeRepository.class,
            invocation -> {
              if (invocation.getMethod().getName().equals("findForUpdate")
                  && !recovered.getAndSet(true)) {
                // 다른 트랜잭션에서 실제 복구가 돈다(가져간 지 오래된 것처럼 시각만 당김)
                java.util.concurrent.CompletableFuture.runAsync(
                        () -> {
                          jdbc.update(
                              "UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '20 minutes'"
                                  + " WHERE dedupe_key = ?",
                              "sms:" + notice);
                          recovery.runOnce(100);
                        })
                    .join();
              }
              try {
                return invocation.getMethod().invoke(noticeRepository, invocation.getArguments());
              } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
              }
            });

    worker(kst(22, 0), 50, "fake", recoverFirst).runOnce();

    assertThat(recovered).isTrue();
    assertThat(outbox(notice)).containsEntry("status", "DONE");
    assertThat(notice(notice)).containsEntry("status", "SENT");
    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
  }

  @Test
  void 자정_뒤에도_08시_전이면_그날_08시로_미룬다() {
    UUID notice = enqueueDueAt(kst(3, 0));

    worker(kst(3, 0)).runOnce();

    assertThat(time(outbox(notice), "next_attempt_at")).isEqualTo(kst(8, 0));
  }

  @Test
  void 받는_번호는_하루_다섯_통까지_보내고_여섯째는_다음_날_08시로_미룬다() {
    for (int i = 0; i < 5; i++) {
      enqueueDueAt(kst(10, 0));
    }
    UUID sixth = enqueueDueAt(kst(10, 1));

    worker(kst(10, 5)).runOnce();

    assertThat(gateway.sentBatchIds()).hasSize(5).doesNotContain(sixth);
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isEqualTo(5);
    // 받는 번호 한도에 닿은 통은 전체 한도에도 세지 않는다(둘을 함께 되돌림)
    assertThat(count("sms-total", day)).isEqualTo(5);
    assertThat(outbox(sixth)).containsEntry("status", "PENDING").containsEntry("attempts", 0);
    assertThat(time(outbox(sixth), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(notice(sixth)).containsEntry("status", "REQUESTED");
    assertThat(time(notice(sixth), "scheduled_for")).isEqualTo(kstNext(8, 0));

    worker(kstNext(8, 0)).runOnce();
    assertThat(gateway.sentBatchIds()).contains(sixth);
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day.plusDays(1))).isEqualTo(1);
  }

  @Test
  void 일반_문자는_인증_몫을_뺀_전체_한도_30통에_닿으면_미루고_받는_번호_횟수도_쓰지_않는다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES ('sms-total', ?, 30)",
        day);
    UUID notice = enqueueDueAt(kst(12, 0));

    worker(kst(12, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    assertThat(count("sms-total", day)).isEqualTo(30);
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isZero();
    assertThat(time(outbox(notice), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");
  }

  @Test
  void 일반_문자는_29통까지는_보내_전체_한도_30을_채운다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES ('sms-total', ?, 29)",
        day);
    UUID notice = enqueueDueAt(kst(12, 0));

    worker(kst(12, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).contains(notice);
    assertThat(count("sms-total", day)).isEqualTo(30);
  }

  @Test
  void 요청이_업체로_나가지_않은_것이_확실하면_센_세_키를_모두_되돌리고_다시_시도한다() {
    String recipientKey = "sms:" + phoneHmacs.phoneHmac(phone);
    gateway.respondWith(SmsSendResult.Outcome.NOT_SENT);
    UUID notice = enqueueDueAt(kst(9, 0));

    worker(kst(9, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    assertThat(count(recipientKey, day)).isZero();
    assertThat(count("sms-member:" + sender, day)).isZero();
    assertThat(count("sms-total", day)).isZero();
    assertThat(outbox(notice)).containsEntry("status", "PENDING");
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");

    // 다시 시도해 실제로 나가면 그때 한 번만 센다
    gateway.respondWith(SmsSendResult.Outcome.SENT);
    worker(kst(9, 5)).runOnce();

    assertThat(gateway.sentBatchIds()).contains(notice);
    assertThat(count(recipientKey, day)).isEqualTo(1);
    assertThat(count("sms-member:" + sender, day)).isEqualTo(1);
    assertThat(count("sms-total", day)).isEqualTo(1);
  }

  @Test
  void 업체_접점에서_운영_문자_범위_밖으로_막히면_센_세_키를_모두_되돌리고_취소한다() {
    String recipientKey = "sms:" + phoneHmacs.phoneHmac(phone);
    gateway.respondWith(SmsSendResult.Outcome.SUPPRESSED);
    UUID notice = enqueueDueAt(kst(9, 0));

    worker(kst(9, 0)).runOnce();

    assertThat(count(recipientKey, day)).isZero();
    assertThat(count("sms-member:" + sender, day)).isZero();
    assertThat(count("sms-total", day)).isZero();
    assertThat(outbox(notice)).containsEntry("status", "CANCELLED");
    assertThat(notice(notice)).containsEntry("status", "CANCELLED");
  }

  @Test
  void 업체가_우리_설정_탓으로_받지_않으면_센_세_키를_모두_되돌린다() {
    // #623 A 답: 설정 오류(HELD)는 인증·권한 단계 거절이라 접수되지 않았다. 세면 설정을 고칠 때까지 한도가 바닥난다
    String recipientKey = "sms:" + phoneHmacs.phoneHmac(phone);
    gateway.respondWith(SmsSendResult.Outcome.HELD);
    UUID notice = enqueueDueAt(kst(9, 0));

    worker(kst(9, 0)).runOnce();

    assertThat(count(recipientKey, day)).isZero();
    assertThat(count("sms-member:" + sender, day)).isZero();
    assertThat(count("sms-total", day)).isZero();
    assertThat(outbox(notice)).containsEntry("status", "PENDING");
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");
  }

  @Test
  void 계정_한도에_세지_않은_재통지가_나가지_않으면_센_두_키만_되돌리고_계정_줄은_그대로다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 3)",
        "sms-member:" + sender,
        day);
    gateway.respondWith(SmsSendResult.Outcome.NOT_SENT);
    enqueueDueAt(kst(9, 0), NoticeKind.RENOTIFY);

    worker(kst(9, 0)).runOnce();

    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isZero();
    assertThat(count("sms-total", day)).isZero();
    assertThat(count("sms-member:" + sender, day)).isEqualTo(3);
  }

  @Test
  void 문이_꺼졌으면_나가지_않아도_되돌릴_것이_없다() {
    gateway.respondWith(SmsSendResult.Outcome.NOT_SENT);
    UUID notice = enqueueDueAt(kst(9, 0));

    worker(kst(9, 0), 50, "fake", noticeRepository, gateWithReserve(10, false)).runOnce();

    assertThat(outbox(notice)).containsEntry("status", "PENDING");
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isZero();
    assertThat(count("sms-total", day)).isZero();
  }

  @Test
  void 업체가_실패로_답하거나_결과를_몰라도_센_횟수는_되돌리지_않는다() {
    gateway.respondWith(SmsSendResult.Outcome.UNKNOWN);
    enqueueDueAt(kst(9, 0));
    worker(kst(9, 0)).runOnce();
    gateway.respondWith(SmsSendResult.Outcome.REJECTED);
    enqueueDueAt(kst(9, 0));
    worker(kst(9, 1)).runOnce();

    gateway.respondWith(SmsSendResult.Outcome.RETRY);
    enqueueDueAt(kst(9, 0));
    worker(kst(9, 2)).runOnce();

    // 업체가 받지 않겠다고 답한 다시 시도(RETRY)도 요청은 나갔으므로 되돌리지 않는다
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isEqualTo(3);
  }

  @Test
  void 수신_거부_번호와_꺼진_발송은_한도를_쓰지_않는다() {
    transaction.executeWithoutResult(status -> smsOptOuts.optOut(phone, kst(8, 0)));
    UUID optedOut = enqueueDueAt(kst(9, 0));
    worker(kst(9, 0)).runOnce();
    // 수신 거부는 받는 사람과 상관없이 보내기 전 취소다(03 K, #717·#729)
    assertThat(outbox(optedOut)).containsEntry("status", "CANCELLED");
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isZero();

    UUID disabled = enqueueDueAt(kst(9, 0));
    worker(kst(9, 1), "disabled").runOnce();
    assertThat(outbox(disabled)).containsEntry("status", "FAILED");
    assertThat(count("sms-total", day)).isZero();
  }

  @Test
  void 한도로_며칠_미룬_문자는_처음_보내는_날_한_번_닿지_못해도_바로_최종_실패가_아니다() {
    UUID held = enqueueDueAt(kst(9, 0));
    UUID plain = enqueueDueAt(kst(9, 0));
    // 둘 다 넣은 지 4일(> delivery.unknown-after 3일). held만 미룬 끝(scheduled_for)이 방금이다
    jdbc.update(
        "UPDATE outbox SET created_at = ? WHERE dedupe_key IN (?, ?)",
        Timestamp.from(kst(9, 0).minus(Duration.ofDays(4))),
        "sms:" + held,
        "sms:" + plain);
    // 통지는 넣을 때 보낼 예정 시각 = 넣은 시각이다. 둘 다 4일 전으로, held만 미룬 끝을 방금으로
    jdbc.update(
        "UPDATE notice SET scheduled_for = ?, created_at = ? WHERE id IN (?, ?)",
        Timestamp.from(kst(9, 0).minus(Duration.ofDays(4))),
        Timestamp.from(kst(9, 0).minus(Duration.ofDays(4))),
        held,
        plain);
    jdbc.update(
        "UPDATE notice SET scheduled_for = ? WHERE id = ?", Timestamp.from(kst(8, 0)), held);
    gateway.respondWith(SmsSendResult.Outcome.RETRY);

    worker(kst(9, 0)).runOnce();

    assertThat(outbox(held)).containsEntry("status", "PENDING");
    assertThat(notice(held)).containsEntry("status", "REQUESTED");
    assertThat(outbox(plain)).containsEntry("status", "FAILED");
    assertThat(notice(plain)).containsEntry("status", "FAILED");
  }

  @Test
  void 업체에_닿지_못해_다시_시도하던_줄은_밤에_미뤄도_포기_기준이_옮겨지지_않아_3일_뒤_최종_실패다() {
    // #370 Q1 조건(cheeerry0 7256069167): 첫 업체 시도 전에 미룬 것만 기준을 옮긴다
    gateway.respondWith(SmsSendResult.Outcome.NOT_SENT);
    UUID notice = enqueueDueAt(kst(9, 0));

    worker(kst(9, 0)).runOnce();
    for (int d = 0; d < 3; d++) {
      // 밤에 다시 꺼내면 아침으로 미룬다. 통지의 보낼 예정 시각(포기 기준)은 그대로다
      worker(kst(22, 0).plus(Duration.ofDays(d))).runOnce();
      assertThat(outbox(notice)).containsEntry("status", "PENDING");
      assertThat(time(notice(notice), "scheduled_for")).isEqualTo(kst(9, 0));
      worker(kst(8, 0).plus(Duration.ofDays(d + 1))).runOnce();
    }
    // 넣은 지 3일(09:00)이 되기 전까지는 다시 시도한다(08:00 시도 뒤 다음 시각은 몇 분 뒤)
    assertThat(outbox(notice)).containsEntry("status", "PENDING");
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");

    worker(kst(9, 1).plus(Duration.ofDays(3))).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    assertThat(outbox(notice)).containsEntry("status", "FAILED");
    assertThat(notice(notice)).containsEntry("status", "FAILED");
  }

  @Test
  void 작업자_둘이_마지막_한_통을_함께_세면_하나만_보내고_하나는_미룬다() throws Exception {
    String key = "sms:" + phoneHmacs.phoneHmac(phone);
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 4)", key, day);
    UUID a = enqueueDueAt(kst(11, 0));
    UUID b = enqueueDueAt(kst(11, 0));
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    // 한도 줄을 쥐고 있다가 두 작업자가 모두 그 줄을 기다리는 것을 확인한 뒤 놓는다(실제 경합)
    CompletableFuture<Void> holder =
        CompletableFuture.runAsync(() ->
            transaction.executeWithoutResult(status -> {
              jdbc.queryForList(
                  "SELECT count FROM rate_counter WHERE counter_key = ? AND window_date = ? FOR UPDATE",
                  key,
                  day);
              Integer pid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
              holderPid = pid;
              locked.countDown();
              await(release);
            }));
    assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
    CompletableFuture<Integer> first =
        CompletableFuture.supplyAsync(() -> worker(kst(11, 1), 1).runOnce());
    CompletableFuture<Integer> second =
        CompletableFuture.supplyAsync(() -> worker(kst(11, 1), 1).runOnce());
    waitUntilBlocked(2);
    release.countDown();
    holder.get(10, TimeUnit.SECONDS);
    first.get(10, TimeUnit.SECONDS);
    second.get(10, TimeUnit.SECONDS);

    assertThat(count(key, day)).isEqualTo(5);
    assertThat(gateway.sentBatchIds()).containsAnyOf(a, b).hasSize(1);
    List<String> statuses =
        List.of(outbox(a).get("status").toString(), outbox(b).get("status").toString());
    assertThat(statuses).containsExactlyInAnyOrder("DONE", "PENDING");
  }

  @Test
  void 보낸_사람_계정의_하루_한도는_맞은편_자리_회원으로_센다() {
    UUID notice = enqueueDueAt(kst(10, 0));

    worker(kst(10, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).contains(notice);
    assertThat(count("sms-member:" + sender, day)).isEqualTo(1);
  }

  @Test
  void 보낸_사람_계정이_하루_20통을_쓰면_미루고_받는_번호와_전체_횟수도_쓰지_않는다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    UUID notice = enqueueDueAt(kst(10, 0));

    worker(kst(10, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    assertThat(outbox(notice)).containsEntry("status", "PENDING").containsEntry("attempts", 0);
    assertThat(time(outbox(notice), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isZero();
    assertThat(count("sms-total", day)).isZero();
  }

  @Test
  void 계정_한도에_닿으면_보낸_사람에게_하루_한_번만_서비스_안_알림을_남기고_문자는_보내지_않는다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    UUID first = enqueueDueAt(kst(10, 0));
    UUID second = enqueueDueAt(kst(10, 0));

    worker(kst(10, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(first, second);
    // 두 통이 모두 미뤄져도 알림은 하나(06 NOTI-9b, 하루 한 번)
    assertThat(limitNotices()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT kind FROM in_app_notification WHERE member_id = ? AND topic = ?",
                String.class,
                sender,
                "SMS_DAILY_LIMIT_REACHED"))
        .isEqualTo("SERVICE");
    // 계정 알림이라 호실·대상이 없다(어느 호실·누구에게 가는 문자인지 담지 않음)
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM in_app_notification WHERE member_id = ? AND topic = ?"
                    + " AND room_record_id IS NULL AND target_id IS NULL",
                Integer.class,
                sender,
                "SMS_DAILY_LIMIT_REACHED"))
        .isEqualTo(1);
    assertThat(count("sms-member-notice:" + sender, day)).isEqualTo(1);
  }

  @Test
  void 탈퇴한_보낸_사람에게는_계정_한도_알림을_만들지_않는다() {
    jdbc.update(
        "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        sender);
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    UUID notice = enqueueDueAt(kst(10, 0));

    worker(kst(10, 0)).runOnce();

    assertThat(time(outbox(notice), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(limitNotices()).isZero();
  }

  @Test
  void 받는_번호와_전체_한도는_보낸_사람에게_알리지_않고_전체_한도는_숫자_지표만_올린다() {
    double before = totalReached();
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES ('sms-total', ?, 30)",
        day);
    enqueueDueAt(kst(12, 0));

    worker(kst(12, 0)).runOnce();

    assertThat(totalReached()).isEqualTo(before + 1);
    assertThat(meters.find("homestamp.sms.daily.total.reached").counter().getId().getTags())
        .isEmpty();
    assertThat(limitNotices()).isZero();

    jdbc.update(
        "DELETE FROM rate_counter WHERE counter_key = 'sms-total' AND window_date = ?", day);
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 5)",
        "sms:" + phoneHmacs.phoneHmac(phone),
        day);
    enqueueDueAt(kst(12, 30));
    worker(kst(12, 30)).runOnce();
    assertThat(limitNotices()).isZero();
    assertThat(totalReached()).isEqualTo(before + 1);
  }

  @Test
  void 받는_번호_한도와_함께_차도_계정_알림과_전체_지표를_각각_낸다() {
    double before = totalReached();
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 5), ('sms-total', ?, 30)",
        "sms:" + phoneHmacs.phoneHmac(phone),
        day,
        day);
    UUID first = enqueueDueAt(kst(10, 0));

    worker(kst(10, 0)).runOnce();

    // 받는 번호 한도에 먼저 닿아도 전체 한도를 마저 본다. 계정 한도는 남아 알림이 없다(받는 번호 한도는 알리지 않음)
    assertThat(gateway.sentBatchIds()).doesNotContain(first);
    assertThat(time(outbox(first), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(totalReached()).isEqualTo(before + 1);
    assertThat(limitNotices()).isZero();

    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    enqueueDueAt(kst(10, 30));
    worker(kst(10, 30)).runOnce();

    // 세 한도가 모두 차면 계정 알림과 전체 지표를 둘 다 낸다
    assertThat(limitNotices()).isEqualTo(1);
    assertThat(totalReached()).isEqualTo(before + 2);
    // 닿은 것을 보느라 센 것은 모두 되돌렸다
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isEqualTo(5);
    assertThat(count("sms-member:" + sender, day)).isEqualTo(20);
    assertThat(count("sms-total", day)).isEqualTo(30);
  }

  @Test
  void 미루기를_저장하지_못하면_한도_알림과_지표를_남기지_않고_다시_미룰_때_남긴다() {
    double before = totalReached();
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20), ('sms-total', ?, 30)",
        "sms-member:" + sender,
        day,
        day);
    UUID notice = enqueueDueAt(kst(10, 0));
    AtomicBoolean failOnce = new AtomicBoolean(true);
    NoticeRepository failingOnce =
        org.mockito.Mockito.mock(
            NoticeRepository.class,
            invocation -> {
              if (invocation.getMethod().getName().equals("findForUpdate")
                  && failOnce.getAndSet(false)) {
                throw new IllegalStateException("미루기 저장 실패");
              }
              try {
                return invocation.getMethod().invoke(noticeRepository, invocation.getArguments());
              } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
              }
            });

    worker(kst(10, 0), 50, "fake", failingOnce).runOnce();

    assertThat(failOnce).isFalse();
    assertThat(outbox(notice)).containsEntry("status", "PENDING").containsEntry("attempts", 1);
    // 미루기가 커밋되지 않았으니 "내일 아침에 보내요" 알림도 지표도 없다
    assertThat(limitNotices()).isZero();
    assertThat(count("sms-member-notice:" + sender, day)).isZero();
    assertThat(totalReached()).isEqualTo(before);

    // 다시 시도(1분 뒤)에서 미루기가 커밋되면 그때 남긴다
    worker(kst(10, 2)).runOnce();
    assertThat(time(outbox(notice), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(limitNotices()).isEqualTo(1);
    assertThat(totalReached()).isEqualTo(before + 1);
  }

  @Test
  void 계정_한도_알림이_실패해도_커밋한_미루기는_그대로다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    UUID notice = enqueueDueAt(kst(10, 0));
    InAppNotifier failing = org.mockito.Mockito.mock(InAppNotifier.class);
    org.mockito.Mockito.doThrow(new IllegalStateException("알림 저장 실패"))
        .when(failing)
        .notify(org.mockito.ArgumentMatchers.any(InfoCommand.class));
    SmsSendGate gate =
        new SmsSendGate(
            quotaRepository,
            phoneHmacs,
            counterparts,
            transactionManager,
            SEOUL,
            java.time.LocalTime.of(21, 0),
            java.time.LocalTime.of(8, 0),
            5,
            20,
            40,
            10,
            true,
            new org.springframework.mock.env.MockEnvironment(),
            failing,
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry());

    worker(kst(10, 0), 50, "fake", noticeRepository, gate).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    assertThat(outbox(notice)).containsEntry("status", "PENDING").containsEntry("attempts", 0);
    assertThat(time(outbox(notice), "next_attempt_at")).isEqualTo(kstNext(8, 0));
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");
    // 알림을 실제로 부른 뒤 실패했다
    org.mockito.Mockito.verify(failing).notify(org.mockito.ArgumentMatchers.any(InfoCommand.class));
    // 알림과 하루 한 번 세기는 같이 되돌려져 다음 미루기 때 다시 남긴다
    assertThat(count("sms-member-notice:" + sender, day)).isZero();
  }

  private int limitNotices() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM in_app_notification WHERE member_id = ? AND topic = ?",
        Integer.class,
        sender,
        "SMS_DAILY_LIMIT_REACHED");
  }

  private double totalReached() {
    io.micrometer.core.instrument.Counter c =
        meters.find("homestamp.sms.daily.total.reached").counter();
    return c == null ? 0 : c.count();
  }

  @Test
  void 재통지는_서버가_보내_보낸_사람_계정_한도에_세지_않는다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    UUID renotify = enqueueDueAt(kst(10, 0), NoticeKind.RENOTIFY);

    worker(kst(10, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).contains(renotify);
    assertThat(count("sms-member:" + sender, day)).isEqualTo(20);
    assertThat(count("sms:" + phoneHmacs.phoneHmac(phone), day)).isEqualTo(1);
    assertThat(count("sms-total", day)).isEqualTo(1);
  }

  @Test
  void 실패한_재통지를_다시_보낸_문자는_보낸_측이_누른_것이라_계정_한도에_센다() {
    UUID request = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,"
            + " created_at, version) VALUES (?, ?, 'END_REQUEST', 'TENANT', 'WAITING', now(), 0)",
        request,
        room);
    UUID failed = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO notice (id, room_record_id, response_request_id, recipient_party_id, kind,"
            + " channel, status, failed_at, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'RENOTIFY', 'SMS', 'FAILED', now(), now(), 0)",
        failed,
        room,
        request,
        party);
    UUID resent =
        transaction.execute(
            status -> noticeOutbox.enqueueResend(noticeRepository.findById(failed).orElseThrow()));
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = ?, created_at = ? WHERE dedupe_key = ?",
        Timestamp.from(kst(10, 0)),
        Timestamp.from(kst(10, 0)),
        "sms:" + resent);
    jdbc.update(
        "UPDATE notice SET scheduled_for = ?, created_at = ? WHERE id = ?",
        Timestamp.from(kst(10, 0)),
        Timestamp.from(kst(10, 0)),
        resent);

    worker(kst(10, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).contains(resent);
    assertThat(count("sms-member:" + sender, day)).isEqualTo(1);
  }

  @Test
  void 서버가_보내는_안내도_보낸_사람_계정_한도에_세지_않는다() {
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 20)",
        "sms-member:" + sender,
        day);
    UUID info = enqueueDueAt(kst(10, 0), NoticeKind.INFO);

    worker(kst(10, 0)).runOnce();

    assertThat(gateway.sentBatchIds()).contains(info);
    assertThat(count("sms-member:" + sender, day)).isEqualTo(20);
  }

  @Test
  void 인증_문자_몫이_0보다_작거나_전체_한도_이상이면_시작하지_않는다() {
    for (int reserve : new int[] {-1, 40, 41}) {
      assertThatThrownBy(() -> gateWithReserve(reserve))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("sms.daily.verify-reserve");
    }
    gateWithReserve(0);
    gateWithReserve(39);
  }

  @Test
  void 정리는_어제보다_앞의_문자_한도_줄만_지우고_다른_키와_오늘_어제는_남긴다() {
    LocalDate today = LocalDate.now(SEOUL);
    String key = "sms:" + phoneHmacs.phoneHmac(phone);
    String other = "upload:" + UUID.randomUUID();
    for (LocalDate d : List.of(today, today.minusDays(1), today.minusDays(2))) {
      jdbc.update(
          "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 1), (?, ?, 1)"
              + " ON CONFLICT DO NOTHING",
          key,
          d,
          other,
          d);
    }

    quotaCleanup.purge();

    assertThat(count(key, today)).isEqualTo(1);
    assertThat(count(key, today.minusDays(1))).isEqualTo(1);
    assertThat(count(key, today.minusDays(2))).isZero();
    assertThat(count(other, today.minusDays(2))).isEqualTo(1);
    String notice = "sms-member-notice:" + UUID.randomUUID();
    jdbc.update(
        "INSERT INTO rate_counter (counter_key, window_date, count) VALUES (?, ?, 1)",
        notice,
        today.minusDays(2));
    quotaCleanup.purge();
    assertThat(count(notice, today.minusDays(2))).isZero();
    jdbc.update("DELETE FROM rate_counter WHERE counter_key IN (?, ?)", key, other);
  }

  // ---- 돕는 것 ----

  private volatile Integer holderPid;

  private void waitUntilBlocked(int waiters) throws InterruptedException {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < until) {
      Integer blocked =
          jdbc.queryForObject(
              // 둘째 작업자는 첫째 뒤에 줄 서서 막는 쪽이 첫째로 보인다. 그래서 쥔 쪽이 아니라 한도 줄을 세다 막힌 연결 수를 센다
              """
              SELECT count(*) FROM pg_stat_activity
              WHERE pid <> ? AND cardinality(pg_blocking_pids(pid)) > 0
                AND query LIKE '%INSERT INTO state.rate_counter%'
              """,
              Integer.class, holderPid);
      if (blocked != null && blocked >= waiters) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError(
        "작업자 "
            + waiters
            + "개가 한도 줄을 기다리지 않았어요: "
            + jdbc.queryForList(
                "SELECT pid, state, wait_event_type, pg_blocking_pids(pid)::text AS b, left(query, 60) AS q"
                    + " FROM pg_stat_activity WHERE datname = current_database() AND state <> 'idle'"));
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** 문자를 넣고 그 줄만 정한 시각에 꺼낼 수 있게 옮긴다. 통지 ID를 돌려준다. */
  private UUID enqueueDueAt(Instant at) {
    return enqueueDueAt(at, NoticeKind.REQUEST);
  }

  private UUID enqueueDueAt(Instant at, NoticeKind kind) {
    UUID notice =
        transaction.execute(
            status -> noticeOutbox.enqueueSms(new SmsNoticeCommand(room, party, kind, null, null)));
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = ?, created_at = ? WHERE dedupe_key = ?",
        Timestamp.from(at),
        Timestamp.from(at),
        "sms:" + notice);
    jdbc.update(
        "UPDATE notice SET scheduled_for = ?, created_at = ? WHERE id = ?",
        Timestamp.from(at),
        Timestamp.from(at),
        notice);
    return notice;
  }

  private SmsSendGate gateWithReserve(int reserve) {
    return gateWithReserve(reserve, true);
  }

  private SmsSendGate gateWithReserve(int reserve, boolean enabled) {
    return new SmsSendGate(
        null,
        null,
        null,
        transactionManager,
        SEOUL,
        java.time.LocalTime.of(21, 0),
        java.time.LocalTime.of(8, 0),
        5,
        20,
        40,
        reserve,
        enabled,
        new org.springframework.mock.env.MockEnvironment(),
        null,
        new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
  }

  private OutboxWorker worker(Instant now) {
    return worker(now, 50, "fake");
  }

  private OutboxWorker worker(Instant now, int batchSize) {
    return worker(now, batchSize, "fake");
  }

  private OutboxWorker worker(Instant now, String smsMode) {
    return worker(now, 50, smsMode);
  }

  private OutboxWorker worker(Instant now, int batchSize, String smsMode) {
    return worker(now, batchSize, smsMode, noticeRepository);
  }

  private OutboxWorker worker(
      Instant now, int batchSize, String smsMode, NoticeRepository notices) {
    return worker(now, batchSize, smsMode, notices, sendGate);
  }

  private OutboxWorker worker(
      Instant now, int batchSize, String smsMode, NoticeRepository notices, SmsSendGate gate) {
    return new OutboxWorker(
        outboxRepository,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        Clock.fixed(now, ZoneOffset.UTC),
        transactionManager,
        batchSize,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        gate,
        smsMode);
  }

  private Instant kst(int hour, int minute) {
    return LocalDateTime.of(day, java.time.LocalTime.of(hour, minute)).atZone(SEOUL).toInstant();
  }

  private Instant kstNext(int hour, int minute) {
    return LocalDateTime.of(day.plusDays(1), java.time.LocalTime.of(hour, minute))
        .atZone(SEOUL)
        .toInstant();
  }

  private Map<String, Object> outbox(UUID notice) {
    return jdbc.queryForMap(
        "SELECT status, attempts, next_attempt_at FROM outbox WHERE dedupe_key = ?",
        "sms:" + notice);
  }

  private Map<String, Object> notice(UUID notice) {
    return jdbc.queryForMap("SELECT status, scheduled_for FROM notice WHERE id = ?", notice);
  }

  private int count(String key, LocalDate window) {
    List<Integer> rows =
        jdbc.queryForList(
            "SELECT count FROM rate_counter WHERE counter_key = ? AND window_date = ?",
            Integer.class,
            key,
            window);
    return rows.isEmpty() ? 0 : rows.getFirst();
  }

  private static Instant time(Map<String, Object> row, String column) {
    return ((Timestamp) row.get(column)).toInstant();
  }
}
