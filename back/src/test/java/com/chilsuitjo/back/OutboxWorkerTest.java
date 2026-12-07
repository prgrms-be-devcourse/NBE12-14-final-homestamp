package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.notification.dto.DeliveryQuery;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsMessage;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.rule.DeliveryOutcome;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeFailureCause;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.SoloRule;
import com.chilsuitjo.back.notification.service.InMemoryRecipientDirectory;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.JpaSmsSendHold;
import com.chilsuitjo.back.notification.service.LinkAddresses;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.OutboxPoller;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.notification.service.RecipientDirectory;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsRecipientScope;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import com.chilsuitjo.back.notification.service.SmsSendHold;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 아웃박스 최소판(04 4-2): 행동 트랜잭션 안에서 넣고, 커밋된 뒤 작업자가 꺼내 보낸다. {@code SKIP LOCKED}는 진짜 PostgreSQL에서만 확인되므로
 * Testcontainers로 돌리고, 작업자가 따로 커밋해야 해서 테스트 트랜잭션으로 감싸지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false"
    })
@ActiveProfiles("test")
class OutboxWorkerTest {

  /**
   * 번호 조회는 test 코드의 가짜로 둔다. room 실제 구현({@code JpaRecipientDirectory})이 있어도 {@code @Primary}라 작업자는
   * 이것을 받는다.
   */
  @TestConfiguration
  static class RecipientsConfig {
    @Bean
    @Primary
    InMemoryRecipientDirectory testRecipientDirectory() {
      return new InMemoryRecipientDirectory();
    }
  }

  @Autowired private SmsSendGate sendGate;
  @Autowired private NoticeOutbox noticeOutbox;
  @Autowired private OutboxWorker worker;
  @Autowired private FakeSmsGateway gateway;
  @Autowired private InMemoryRecipientDirectory recipients;
  @Autowired private InviteLinks inviteLinks;
  @Autowired private LinkAddresses linkAddresses;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ApplicationContext context;
  @Autowired private OutboxRepository outboxRepository;
  @Autowired private NoticeRepository noticeRepository;
  @Autowired private Clock clock;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private DeliveryPollSchedule deliveryPollSchedule;
  @Autowired private SmsOptOuts smsOptOuts;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private JpaSmsSendHold sendHold;
  @Autowired private MeterRegistry meters;

  private UUID room;
  private UUID party;

  @BeforeEach
  void setUp() {
    // 설정 오류(HELD) 테스트가 시작한 전체 보류가 다른 테스트로 새지 않게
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
        VALUES (?, '9999999998', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    party = party("LANDLORD");
    recipients.seedRecipient(party, new Recipient.Invitee("01012345678"));
  }

  /** 받는 자리. 통지는 같은 호실의 자리만 가리킬 수 있다(V1 {@code fk_notice_recipient_party_id_room}). */
  private UUID party(String side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, status, created_at, version)
        VALUES (?, ?, ?, 'INVITED', CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side);
    return id;
  }

  /** #677 1번: 요청·재통지 문자는 보내기 직전 요청이 기다림이 아니면 보내지 않고 보내기 전 취소로 끝낸다. */
  @Test
  void 요청이_이미_기다림이_아니면_요청_문자를_보내지_않고_보내기_전_취소로_끝낸다() {
    for (String closed : new String[] {"ANSWERED", "WITHDRAWN", "UNCONFIRMED"}) {
      for (NoticeKind kind : new NoticeKind[] {NoticeKind.REQUEST, NoticeKind.RENOTIFY}) {
        UUID requestId = request("WAITING");
        UUID noticeId = enqueue(kind, requestId);
        jdbc.update("UPDATE response_request SET status = ? WHERE id = ?", closed, requestId);

        worker.runOnce();

        assertThat(gateway.sentBatchIds()).as(closed + "/" + kind).doesNotContain(noticeId);
        assertThat(notice(noticeId).get("status")).as(closed + "/" + kind).isEqualTo("CANCELLED");
        assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
        assertThat(notice(noticeId).get("sent_at")).isNull();
      }
    }
  }

  @Test
  void 닫힌_요청의_문자도_보내기_전_취소이고_disabled에서도_같다() {
    UUID requestId = request("WAITING");
    UUID noticeId = enqueue(NoticeKind.REQUEST, requestId);
    jdbc.update(
        "UPDATE response_request SET status = 'CLOSED', closed_reason = 'SHARING_STOPPED',"
            + " closed_at = CURRENT_TIMESTAMP WHERE id = ?",
        requestId);
    worker.runOnce();
    assertThat(notice(noticeId).get("status")).isEqualTo("CANCELLED");

    SmsGateway never = mock(SmsGateway.class);
    UUID answered = request("WAITING", "CLOSE_CONFIRM");
    UUID cancelledWhileDisabled = enqueue(NoticeKind.REQUEST, answered);
    jdbc.update("UPDATE response_request SET status = 'ANSWERED' WHERE id = ?", answered);
    UUID stillWaiting = enqueue(NoticeKind.REQUEST, request("WAITING", "AMOUNT_CONFIRM"));

    workerWith(recipients, never, "disabled").runOnce();

    verifyNoInteractions(never);
    // 닫힌 요청은 꺼진 동안에도 취소, 기다리는 요청은 지금처럼 줄만 끝내고 통지는 발송 요청됨
    assertThat(notice(cancelledWhileDisabled).get("status")).isEqualTo("CANCELLED");
    assertThat(notice(stillWaiting).get("status")).isEqualTo("REQUESTED");
    assertThat(outboxStatus(stillWaiting)).isEqualTo("FAILED");
  }

  @Test
  void 기다리는_요청의_문자와_요청이_닫혀도_초대_문자는_보낸다() {
    UUID waiting = enqueue(NoticeKind.REQUEST, request("WAITING"));
    UUID closedRequest = request("WAITING", "CLOSE_CONFIRM");
    UUID invite = enqueue(NoticeKind.INVITE, closedRequest);
    jdbc.update("UPDATE response_request SET status = 'ANSWERED' WHERE id = ?", closedRequest);

    worker.runOnce();

    assertThat(gateway.sentBatchIds()).contains(waiting, invite);
    assertThat(notice(waiting).get("status")).isEqualTo("SENT");
    assertThat(notice(invite).get("status")).isEqualTo("SENT");
  }

  @Test
  void 트랜잭션_밖에서_넣으면_거절한다() {
    assertThatThrownBy(() -> noticeOutbox.enqueueSms(command()))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void 넣은_통지와_문자_줄은_같은_트랜잭션이라_롤백되면_함께_사라진다() {
    UUID[] noticeId = new UUID[1];
    transaction.executeWithoutResult(status -> {
      noticeId[0] = noticeOutbox.enqueueSms(command());
      status.setRollbackOnly();
    });

    assertThat(count("notice", "id = ?", noticeId[0])).isZero();
    assertThat(count("outbox", "dedupe_key = ?", "sms:" + noticeId[0])).isZero();
  }

  @Test
  void 문자_줄에는_통지_ID만_있고_번호는_없다() {
    UUID noticeId = enqueue();

    String payload =
        jdbc.queryForObject(
            "SELECT payload::text FROM outbox WHERE dedupe_key = ?",
            String.class,
            "sms:" + noticeId);

    assertThat(payload).contains(noticeId.toString()).doesNotContain("01012345678");
    assertThat(
            jdbc.queryForObject(
                "SELECT payload->>'noticeId' FROM outbox WHERE dedupe_key = ?",
                String.class,
                "sms:" + noticeId))
        .isEqualTo(noticeId.toString());
  }

  @Test
  void 작업자가_보내면_통지는_SENT가_되고_줄은_DONE이다() {
    UUID noticeId = enqueue();

    worker.runOnce();

    Map<String, Object> notice = notice(noticeId);
    assertThat(notice.get("status")).isEqualTo("SENT");
    assertThat(notice.get("provider_message_id")).isEqualTo("fake-" + noticeId);
    assertThat(notice.get("batch_lead_id")).isEqualTo(noticeId);
    assertThat(notice.get("sent_at")).isNotNull();
    assertThat(notice.get("next_poll_at")).isNotNull();
    // 전달 확인 기한은 보낸 시각 + 설정(app.delivery.unknown-after, 3일)으로 보낼 때 저장한다(06 0-1)
    assertThat(time(notice, "delivery_check_due_at"))
        .isEqualTo(time(notice, "sent_at").plus(Duration.ofDays(3)));
    assertThat(outboxStatus(noticeId)).isEqualTo("DONE");
    assertThat(gateway.sentBatchIds()).containsExactly(noticeId);
  }

  @Test
  void 전체_문자_보류_중에는_줄을_꺼내지_않고_풀면_보내기_직전_검사를_거쳐_보낸다() {
    UUID noticeId = enqueue();
    sendHold.start(JpaSmsSendHold.Reason.PROVIDER_CONFIG);
    try {
      assertThat(worker.runOnce()).isZero();

      assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
      assertThat(
              jdbc.queryForObject(
                  "SELECT attempts FROM outbox WHERE dedupe_key = ?",
                  Integer.class,
                  "sms:" + noticeId))
          .isZero();
      assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
      assertThat(gateway.sentBatchIds()).isEmpty();

      jdbc.update(
          "UPDATE sms_send_hold SET released_at = greatest(now(), started_at) WHERE released_at IS NULL");
      worker.runOnce();

      assertThat(notice(noticeId).get("status")).isEqualTo("SENT");
      assertThat(gateway.sentBatchIds()).containsExactly(noticeId);
    } finally {
      jdbc.update("DELETE FROM sms_send_hold");
    }
  }

  @Test
  void 사흘_넘는_보류가_풀린_뒤_한_번_닿지_못해도_보류_기간만큼_포기하지_않는다() {
    // #639 A 리뷰: 보류 동안 꺼내지 않은 줄이 풀리자마자 RETRY 한 번으로 최종 실패(다시 보내기·혼자 진행)가 되지 않게
    gateway.respondWith(SmsSendResult.Outcome.RETRY);
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '4 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    jdbc.update(
        "INSERT INTO sms_send_hold (id, reason, started_at, released_at) VALUES"
            + " (gen_random_uuid(), 'PROVIDER_CONFIG', CURRENT_TIMESTAMP - INTERVAL '4 days',"
            + " CURRENT_TIMESTAMP - INTERVAL '1 minute')");
    try {
      worker.runOnce();

      assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
      assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    } finally {
      jdbc.update("DELETE FROM sms_send_hold");
    }

    // 보류가 없던 줄은 지금처럼 기한이 지나면 포기한다
    UUID other = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '4 days' WHERE dedupe_key = ?",
        "sms:" + other);
    worker.runOnce();
    assertThat(outboxStatus(other)).isEqualTo("FAILED");
  }

  @Test
  void 업체가_설정_오류로_받지_않으면_전체_보류를_시작하고_다음_판에는_꺼내지_않는다() {
    gateway.respondWith(SmsSendResult.Outcome.HELD);
    UUID first = enqueue();
    try {
      worker.runOnce();

      assertThat(
              jdbc.queryForObject(
                  "SELECT reason FROM sms_send_hold WHERE released_at IS NULL", String.class))
          .isEqualTo("PROVIDER_CONFIG");
      UUID second = enqueue();
      gateway.respondWith(SmsSendResult.Outcome.SENT);
      jdbc.update("UPDATE outbox SET next_attempt_at = now() WHERE dedupe_key = ?", "sms:" + first);

      assertThat(worker.runOnce()).isZero();
      assertThat(gateway.sentBatchIds()).isEmpty();
      assertThat(outboxStatus(second)).isEqualTo("PENDING");
    } finally {
      jdbc.update("DELETE FROM sms_send_hold");
    }
  }

  @Test
  void 설정_오류가_아닌_결과는_전체_보류를_시작하지_않는다() {
    for (SmsSendResult.Outcome outcome :
        List.of(
            SmsSendResult.Outcome.RETRY,
            SmsSendResult.Outcome.NOT_SENT,
            SmsSendResult.Outcome.UNKNOWN,
            SmsSendResult.Outcome.REJECTED,
            // 업체 접점의 운영 문자 범위 밖 차단(#635)은 그 받는 사람만의 일이라 전체 보류가 아니다
            SmsSendResult.Outcome.SUPPRESSED)) {
      gateway.respondWith(outcome);
      enqueue();
      worker.runOnce();
    }
    assertThat(jdbc.queryForObject("SELECT count(*) FROM sms_send_hold", Long.class)).isZero();
  }

  @Test
  void 이번_판_안에서_보류가_시작되면_남은_줄은_꺼내지_않는다() {
    UUID first = enqueue();
    UUID second = enqueue();
    int[] calls = {0};
    SmsSendHold startsAfterFirst = () -> calls[0]++ >= 1;
    OutboxWorker held =
        new OutboxWorker(
            outboxRepository,
            noticeRepository,
            inviteLinks,
            linkAddresses,
            recipients,
            smsOptOuts,
            gateway,
            clock,
            transactionManager,
            50,
            List.of(Duration.ofMinutes(1)),
            Duration.ofDays(3),
            deliveryPollSchedule,
            sendGate,
            "fake",
            startsAfterFirst);
    try {
      assertThat(held.runOnce()).isEqualTo(1);
      assertThat(gateway.sentBatchIds()).hasSize(1);
      assertThat(List.of(outboxStatus(first), outboxStatus(second)))
          .containsExactlyInAnyOrder("DONE", "PENDING");
    } finally {
      jdbc.update("DELETE FROM sms_send_hold");
    }
  }

  @Test
  void 보낼_때의_기한_설정으로_전달_확인_기한과_첫_조회를_함께_정해_저장한다() {
    UUID shortDue = enqueue();
    sender(Duration.ofMinutes(5)).runOnce();
    Map<String, Object> five = notice(shortDue);
    Instant fiveSentAt = time(five, "sent_at");
    assertThat(time(five, "delivery_check_due_at"))
        .isEqualTo(fiveSentAt.plus(Duration.ofMinutes(5)));
    assertThat(time(five, "next_poll_at")).isEqualTo(fiveSentAt.plus(Duration.ofMinutes(1)));

    // 기한이 첫 조회 간격보다 짧으면 첫 조회는 기한에 잡힌다(기한을 넘겨 예약하지 않음)
    UUID tinyDue = enqueue();
    sender(Duration.ofSeconds(30)).runOnce();
    Map<String, Object> tiny = notice(tinyDue);
    Instant tinySentAt = time(tiny, "sent_at");
    assertThat(time(tiny, "delivery_check_due_at")).isEqualTo(tinySentAt.plusSeconds(30));
    assertThat(time(tiny, "next_poll_at")).isEqualTo(tinySentAt.plusSeconds(30));

    // 앞서 보낸 통지의 기한은 뒤의 다른 설정 작업자가 돌아도 그대로다
    sender(Duration.ofDays(7)).runOnce();
    assertThat(time(notice(shortDue), "delivery_check_due_at"))
        .isEqualTo(fiveSentAt.plus(Duration.ofMinutes(5)));
  }

  /** 기한 설정이 틀리면 문자를 보낸 뒤가 아니라 작업자를 만들 때 멈춘다(보낸 뒤 기한 계산에서 실패하면 문자 줄이 SENDING에 남음). */
  @Test
  void 전달_확인_기한_설정이_틀리면_작업자를_만들지_않는다() {
    for (Duration bad :
        List.of(
            Duration.ZERO,
            Duration.ofSeconds(-1),
            Duration.ofNanos(500),
            Duration.ofNanos(1_500))) {
      assertThatThrownBy(() -> sender(bad))
          .as(bad.toString())
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("app.delivery.unknown-after");
    }
    assertThatThrownBy(() -> sender(null)).isInstanceOf(IllegalArgumentException.class);
    sender(Duration.ofNanos(1_000));
  }

  @Test
  void 다른_조회_설정의_첫_간격을_보낼_때_저장한다() {
    UUID noticeId = enqueue();
    DeliveryPollSchedule configured =
        new DeliveryPollSchedule(
            List.of(Duration.ofMinutes(2), Duration.ofMinutes(7), Duration.ofMinutes(10)));
    OutboxWorker sender =
        new OutboxWorker(
            outboxRepository,
            noticeRepository,
            inviteLinks,
            linkAddresses,
            recipients,
            smsOptOuts,
            gateway,
            clock,
            transactionManager,
            50,
            List.of(Duration.ofMinutes(1)),
            Duration.ofDays(3),
            configured,
            sendGate,
            "fake");

    sender.runOnce();

    Map<String, Object> saved = notice(noticeId);
    Instant sentAt = ((Timestamp) saved.get("sent_at")).toInstant();
    Instant nextPollAt = ((Timestamp) saved.get("next_poll_at")).toInstant();
    assertThat(nextPollAt).isEqualTo(sentAt.plus(Duration.ofMinutes(2)));
  }

  @Test
  void 한_번_보낸_줄은_다시_돌아도_또_보내지_않는다() {
    UUID noticeId = enqueue();

    worker.runOnce();
    worker.runOnce();

    assertThat(gateway.sentBatchIds()).containsExactly(noticeId);
  }

  @Test
  void 결과를_모르면_보낸_것으로_보고_다시_보내지_않는다() {
    gateway.respondWith(SmsSendResult.Outcome.UNKNOWN);
    UUID noticeId = enqueue();

    worker.runOnce();
    worker.runOnce();

    assertThat(notice(noticeId).get("status")).isEqualTo("SENT");
    assertThat(notice(noticeId).get("provider_message_id")).isNull();
    // 결과 모름도 보낸 것으로 보므로 같은 방식으로 기한을 저장한다(04 4-2)
    assertThat(time(notice(noticeId), "delivery_check_due_at"))
        .isEqualTo(time(notice(noticeId), "sent_at").plus(Duration.ofDays(3)));
    assertThat(gateway.sentBatchIds()).containsExactly(noticeId);
  }

  @Test
  void 업체가_거절하면_통지는_FAILED다() {
    gateway.respondWith(SmsSendResult.Outcome.REJECTED);
    UUID noticeId = enqueue();

    worker.runOnce();

    assertThat(notice(noticeId).get("status")).isEqualTo("FAILED");
    assertThat(outboxStatus(noticeId)).isEqualTo("DONE");
    // 받는 번호 탓으로 확인한 거절은 원인이 없다(문자가 가지 않음의 근거, 기존 그대로)
    assertThat(notice(noticeId).get("failure_cause")).isNull();
  }

  @Test
  void 앞_범위_검사를_지나고_업체_접점에서_막혀도_다시_시도하지_않고_보내기_전_취소로_끝낸다() {
    // 다시 시도(NOT_SENT)로 두면 포기 때 최종 실패가 되어 다시 보내기·혼자 진행이 열린다(#635 리뷰)
    gateway.respondWith(SmsSendResult.Outcome.SUPPRESSED);
    UUID noticeId = enqueue();

    scopedWorker(phone -> true).runOnce();

    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
    assertThat(
            jdbc.queryForMap(
                "SELECT status, cancelled_at IS NOT NULL AS cancelled, failed_at IS NULL AS not_failed,"
                    + " channel FROM notice WHERE id = ?",
                noticeId))
        .containsEntry("status", "CANCELLED")
        .containsEntry("cancelled", true)
        .containsEntry("not_failed", true)
        .containsEntry("channel", "SMS");

    gateway.respondWith(SmsSendResult.Outcome.SENT);
    scopedWorker(phone -> true).runOnce();
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 업체_접점_범위_밖_차단은_설정_오류와_달리_이번_판을_멈추지_않는다() {
    // SUPPRESSED는 그 받는 사람만의 일이라 HELD처럼 판을 멈추거나 다시 시도로 두지 않는다(#635·#623 교차)
    gateway.respondWith(SmsSendResult.Outcome.SUPPRESSED);
    UUID first = enqueue();
    UUID second = enqueue();

    scopedWorker(phone -> true).runOnce();

    assertThat(outboxStatus(first)).isEqualTo("CANCELLED");
    assertThat(outboxStatus(second)).isEqualTo("CANCELLED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notice WHERE id IN (?, ?) AND failed_at IS NULL"
                    + " AND status = 'CANCELLED'",
                Long.class,
                first,
                second))
        .isEqualTo(2);
  }

  @Test
  void 운영_문자_범위_밖이면_업체를_부르지_않고_보내기_전_취소로_끝내며_범위를_넓혀도_나가지_않는다() {
    UUID noticeId = enqueue();
    List<String> asked = new java.util.ArrayList<>();

    scopedWorker(
            phone -> {
              asked.add(phone);
              return false;
            })
        .runOnce();

    assertThat(asked).hasSize(1);
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
    assertThat(
            jdbc.queryForMap(
                "SELECT status, cancelled_at IS NOT NULL AS cancelled, failed_at IS NULL AS not_failed,"
                    + " channel FROM notice WHERE id = ?",
                noticeId))
        .containsEntry("status", "CANCELLED")
        .containsEntry("cancelled", true)
        .containsEntry("not_failed", true)
        .containsEntry("channel", "SMS");

    // 범위를 넓힌(모두) 뒤에도 취소한 줄은 다시 꺼내지 않는다
    scopedWorker(phone -> true).runOnce();
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
  }

  @Test
  void 운영_문자_범위_판정이_실패하면_보내지_않고_다시_시도한다() {
    UUID noticeId = enqueue();

    scopedWorker(
            phone -> {
              throw new IllegalStateException("키 없음");
            })
        .runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 업체에_닿지_않으면_나중에_다시_보내려고_PENDING으로_둔다() {
    gateway.respondWith(SmsSendResult.Outcome.RETRY);
    UUID noticeId = enqueue();

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT attempts FROM outbox WHERE dedupe_key = ?",
                Integer.class,
                "sms:" + noticeId))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT next_attempt_at > CURRENT_TIMESTAMP FROM outbox WHERE dedupe_key = ?",
                Boolean.class,
                "sms:" + noticeId))
        .isTrue();
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
  }

  @Test
  void 업체에_닿지_못한_채_3일이_지나면_최종_실패다() {
    gateway.respondWith(SmsSendResult.Outcome.RETRY);
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("FAILED");
    // 업체가 한 번도 접수하지 않은 포기는 받는 사람 탓이 아니다: 문자가 가지 않음(⑤)의 근거에서 빠진다(#588 원칙)
    assertThat(notice(noticeId).get("failure_cause")).isEqualTo("OPERATIONAL_SUSPECTED");
  }

  @Test
  void 연결하지_못한_채_3일이_지나_포기해도_운영_원인으로_남아_문자가_가지_않음의_근거가_아니다() {
    gateway.respondWith(SmsSendResult.Outcome.NOT_SENT);
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("failure_cause")).isEqualTo("OPERATIONAL_SUSPECTED");
    assertThat(
            SoloRule.undelivered(
                    RequestKind.DEFECT_CONFIRM,
                    false,
                    true,
                    ((java.sql.Timestamp) notice(noticeId).get("failed_at")).toInstant(),
                    NoticeFailureCause.valueOf((String) notice(noticeId).get("failure_cause")))
                .allowed())
        .isFalse();
  }

  @Test
  void 업체가_우리_설정_탓으로_받지_않으면_다시_보내고_통지는_요청됨_그대로다() {
    gateway.respondWith(SmsSendResult.Outcome.HELD);
    UUID noticeId = enqueue();

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 설정_오류는_3일이_지나도_포기하지_않고_고친_뒤_한_번_닿지_못해도_바로_실패하지_않는다() {
    // #623 (가): 포기하면 첫 통지 없는 기다림이 남아 되살릴 길이 없다. 설정이 틀린 기간은 업체 장애 기한을 쓰지 않는다
    gateway.respondWith(SmsSendResult.Outcome.HELD);
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    jdbc.update(
        "UPDATE notice SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days',"
            + " scheduled_for = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE id = ?",
        noticeId);

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT next_attempt_at > CURRENT_TIMESTAMP + INTERVAL '14 minutes' FROM outbox"
                    + " WHERE dedupe_key = ?",
                Boolean.class,
                "sms:" + noticeId))
        .as("마지막 간격(15분)으로 다시 시도")
        .isTrue();

    // 설정을 고치고 운영자가 보류를 푼 뒤 업체가 한 번 닿지 못해도(RETRY) 3일이 지난 줄이라고 바로 최종 실패가 되지 않는다
    jdbc.update(
        "UPDATE sms_send_hold SET released_at = greatest(now(), started_at) WHERE released_at IS NULL");
    gateway.respondWith(SmsSendResult.Outcome.RETRY);
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP WHERE dedupe_key = ?",
        "sms:" + noticeId);
    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
  }

  @Test
  void 설정_오류를_받으면_이번_판의_남은_줄은_업체를_부르지_않고_대기로_둔다() {
    gateway.respondWith(SmsSendResult.Outcome.HELD);
    UUID first = enqueue();
    UUID second = enqueue();

    assertThat(worker.runOnce()).isEqualTo(1);

    assertThat(
            jdbc.queryForList(
                "SELECT attempts FROM outbox WHERE dedupe_key IN (?, ?) ORDER BY attempts",
                Integer.class,
                "sms:" + first,
                "sms:" + second))
        .containsExactly(0, 1);
    assertThat(outboxStatus(first)).isEqualTo("PENDING");
    assertThat(outboxStatus(second)).isEqualTo("PENDING");
  }

  @Test
  void 수신자_조회_예외가_최종_실패하면_통지와_아웃박스가_함께_실패한다() {
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    RecipientDirectory failingRecipients = mock(RecipientDirectory.class);
    when(failingRecipients.resolve(party)).thenThrow(new IllegalStateException("조회 실패"));
    OutboxWorker failingWorker = workerWith(failingRecipients, noticeRepository);

    failingWorker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("FAILED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 수신자_조회_예외는_기한_전이면_다시_시도한다() {
    UUID noticeId = enqueue();
    RecipientDirectory failingRecipients = mock(RecipientDirectory.class);
    when(failingRecipients.resolve(party)).thenThrow(new IllegalStateException("조회 실패"));

    workerWith(failingRecipients, noticeRepository).runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 통지_조회_예외_뒤_결과_저장때_다시_찾아_함께_실패한다() {
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    NoticeRepository failingOnce = mock(NoticeRepository.class, delegatesTo(noticeRepository));
    doThrow(new IllegalStateException("일시적 조회 실패")).when(failingOnce).findById(noticeId);

    workerWith(recipients, failingOnce).runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("FAILED");
  }

  @Test
  void 문자가_꺼진_동안_앞_단계_장애로_포기해도_통지는_최종_실패가_아니다() {
    // 업체를 부른 적이 없으니 업체 실패가 아니다. 최종 실패는 다시 보내기·문자가 가지 않음(혼자 진행, 03 1-1 ⑤)의 근거라 열면 안 된다(#539)
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    NoticeRepository failingOnce = mock(NoticeRepository.class, delegatesTo(noticeRepository));
    doThrow(new IllegalStateException("일시적 조회 실패")).when(failingOnce).findById(noticeId);
    SmsGateway never = mock(SmsGateway.class);

    workerWith(recipients, failingOnce, never, "disabled").runOnce();

    verifyNoInteractions(never);
    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(notice(noticeId).get("failed_at")).isNull();
    assertThat(notice(noticeId).get("sent_at")).isNull();
  }

  @Test
  void 결과_저장_중_통지_잠금이_실패하면_부분_커밋하지_않는다() {
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    RecipientDirectory failingRecipients = mock(RecipientDirectory.class);
    when(failingRecipients.resolve(party)).thenThrow(new IllegalStateException("조회 실패"));
    NoticeRepository failingLock = mock(NoticeRepository.class, delegatesTo(noticeRepository));
    doThrow(new IllegalStateException("DB 오류")).when(failingLock).findForUpdate(noticeId);

    workerWith(failingRecipients, failingLock).runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("SENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 결과_저장_DB_제약이_실패하면_두_상태_변경이_되돌아간다() {
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    RecipientDirectory failingRecipients = mock(RecipientDirectory.class);
    when(failingRecipients.resolve(party)).thenThrow(new IllegalStateException("조회 실패"));
    jdbc.execute(
        "ALTER TABLE state.notice ADD CONSTRAINT test_reject_failed CHECK (status <> 'FAILED') NOT VALID");
    try {
      workerWith(failingRecipients, noticeRepository).runOnce();
      assertThat(outboxStatus(noticeId)).isEqualTo("SENDING");
      assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
      assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    } finally {
      jdbc.execute("ALTER TABLE state.notice DROP CONSTRAINT test_reject_failed");
    }
  }

  @Test
  void 통지가_실제로_없으면_발송하지_않고_작업을_끝낸다() {
    UUID noticeId = enqueue();
    jdbc.update("DELETE FROM notice WHERE id = ?", noticeId);

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("DONE");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"noticeId\":null}",
        "{\"noticeId\":123}",
        "{\"noticeId\":\"invalid\"}",
        "{\"noticeId\":\"------------------------------------\"}",
        "{\"nested\":{\"noticeId\":\"00000000-0000-0000-0000-000000000001\"}}",
        "[]"
      })
  void 잘못된_문자_payload는_실패하고_발송하지_않는다(String payload) {
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE state.outbox SET payload = CAST(? AS jsonb) WHERE dedupe_key = ?",
        payload,
        "sms:" + noticeId);

    worker.runOnce();
    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  @Test
  void 다른_통지를_가리키는_payload는_발송하지_않는다() {
    UUID original = enqueue();
    UUID other = enqueue();
    jdbc.update("UPDATE state.outbox SET status = 'DONE' WHERE dedupe_key = ?", "sms:" + other);
    jdbc.update(
        "UPDATE state.outbox SET payload = CAST(? AS jsonb) WHERE dedupe_key = ?",
        "{\"noticeId\":\"" + other + "\"}",
        "sms:" + original);

    worker.runOnce();

    assertThat(outboxStatus(original)).isEqualTo("FAILED");
    assertThat(notice(original).get("status")).isEqualTo("REQUESTED");
    assertThat(notice(other).get("status")).isEqualTo("REQUESTED");
    assertThat(gateway.sentBatchIds()).isEmpty();
  }

  /** 운영 문자 범위(#588)만 다른 작업자. */
  private OutboxWorker scopedWorker(SmsRecipientScope scope) {
    return new OutboxWorker(
        outboxRepository,
        noticeRepository,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        "fake",
        scope);
  }

  private OutboxWorker workerWith(RecipientDirectory directory, SmsGateway sender, String smsMode) {
    return new OutboxWorker(
        outboxRepository,
        noticeRepository,
        inviteLinks,
        linkAddresses,
        directory,
        smsOptOuts,
        sender,
        clock,
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        smsMode);
  }

  private OutboxWorker workerWith(
      RecipientDirectory directory, SmsOptOuts optOuts, SmsGateway sender) {
    return new OutboxWorker(
        outboxRepository,
        noticeRepository,
        inviteLinks,
        linkAddresses,
        directory,
        optOuts,
        sender,
        clock,
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        "fake");
  }

  private OutboxWorker workerWith(
      RecipientDirectory directory,
      NoticeRepository repository,
      SmsGateway sender,
      String smsMode) {
    return new OutboxWorker(
        outboxRepository,
        repository,
        inviteLinks,
        linkAddresses,
        directory,
        smsOptOuts,
        sender,
        clock,
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        smsMode);
  }

  private OutboxWorker workerWith(RecipientDirectory directory, NoticeRepository repository) {
    return new OutboxWorker(
        outboxRepository,
        repository,
        inviteLinks,
        linkAddresses,
        directory,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        "fake");
  }

  /** 받을 회원이 없는 두 결과는 보내지 않고 줄만 끝내며, 업체 실패가 아니라 통지는 최종 실패가 아니다. */
  @Test
  void 보낼_번호가_없으면_보내지_않고_통지를_최종_실패로_두지_않는다() {
    List<Recipient> withoutPhone =
        List.of(new Recipient.InviteeWithoutPhone(), new Recipient.Unavailable());
    for (Recipient recipient : withoutPhone) {
      recipients.seedRecipient(party, recipient);
      UUID noticeId = enqueue();

      worker.runOnce();

      assertThat(notice(noticeId).get("status")).as(recipient.toString()).isEqualTo("REQUESTED");
      assertThat(outboxStatus(noticeId)).as(recipient.toString()).isEqualTo("FAILED");
      assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    }
  }

  /**
   * 번호가 풀린 회원(#100)은 보내지 않고 통지를 보내기 전 취소로 끝낸다(줄도 취소). 서비스 안 알림 시각으로 세는 것은 {@code
   * ConnectedRenotifyTest}가 실제 요청으로 본다.
   */
  @Test
  void 번호가_풀린_회원에게는_보내지_않고_통지를_취소로_끝낸다() {
    recipients.seedRecipient(party, new Recipient.UnverifiedMember(UUID.randomUUID()));
    UUID noticeId = enqueue();

    worker.runOnce();

    assertThat(notice(noticeId).get("status")).isEqualTo("CANCELLED");
    assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
  }

  /** 번호가 있는 두 결과만 보내고, 업체에는 resolve가 준 번호가 그대로 간다. */
  @Test
  void 인증된_회원과_초대_번호가_있는_자리에는_그_번호로_보낸다() {
    SmsGateway capturing = mock(SmsGateway.class);
    when(capturing.send(any())).thenReturn(SmsSendResult.sent("captured"));
    RecipientDirectory directory = mock(RecipientDirectory.class);
    when(directory.resolve(party))
        .thenReturn(new Recipient.VerifiedMember(UUID.randomUUID(), "01033334444"));
    UUID noticeId = enqueue();

    workerWith(directory, capturing, "fake").runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(capturing).send(sent.capture());
    assertThat(sent.getValue().phone()).isEqualTo("01033334444");
    assertThat(sent.getValue().batchLeadId()).isEqualTo(noticeId);
    assertThat(notice(noticeId).get("status")).isEqualTo("SENT");
    assertThat(notice(noticeId).get("delivery_check_due_at")).isNotNull();
    assertThat(outboxStatus(noticeId)).isEqualTo("DONE");
  }

  /**
   * disabled는 받는 사람을 읽지 않고(resolve의 지어내지 않는 예외에 닿지 않음) 업체도 부르지 않은 채 줄을 끝낸다. 다시 시도하지 않아 켤 때 한꺼번에 나가지
   * 않고, 통지는 최종 실패가 아니다(decisions 2026-11-25 운영 문자 모드).
   */
  @Test
  void disabled에서는_받는_사람을_읽지_않고_보내지_않은_채_끝낸다() {
    SmsGateway never = mock(SmsGateway.class);
    RecipientDirectory directory = mock(RecipientDirectory.class);
    UUID noticeId = enqueue();

    workerWith(directory, never, "disabled").runOnce();

    verifyNoInteractions(directory, never);
    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
    assertThat(notice(noticeId).get("sent_at")).isNull();
  }

  /** 가입 전 상대(초대 번호)가 넣은 뒤 수신 거부가 되면 업체를 부르지 않고 통지와 줄을 보내기 전 취소로 끝낸다. 최종 실패가 아니다(다시 보내기 없음). */
  @Test
  void 초대_번호가_수신_거부면_보내지_않고_보내기_전_취소로_끝내며_최종_실패로_두지_않는다() {
    UUID noticeId = enqueue();
    String hmac = phoneHmacs.phoneHmac("010-1234-5678");
    jdbc.update("INSERT INTO state.sms_opt_out (phone_hmac, created_at) VALUES (?, now())", hmac);
    try {
      worker.runOnce();
    } finally {
      jdbc.update("DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", hmac);
    }

    // 초대 번호도 회원과 같이 보내기 전 취소다(A 7302051494 (나)). 업체 호출·보낸 시각·최종 실패 없음
    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
    assertThat(notice(noticeId).get("status")).isEqualTo("CANCELLED");
    assertThat(notice(noticeId).get("sent_at")).isNull();
    assertThat(notice(noticeId).get("failed_at")).isNull();
  }

  /** 연결된 회원의 번호가 수신 거부면 문자 통지와 줄을 보내기 전 취소로 끝낸다(한 줄이 "곧 보낼게요"에 멈추지 않음). 최종 실패가 아니다. */
  @Test
  void 회원의_번호가_수신_거부면_보내지_않고_보내기_전_취소로_끝낸다() {
    recipients.seedRecipient(party, new Recipient.VerifiedMember(UUID.randomUUID(), "01012345678"));
    UUID noticeId = enqueue();
    String hmac = phoneHmacs.phoneHmac("010-1234-5678");
    jdbc.update("INSERT INTO state.sms_opt_out (phone_hmac, created_at) VALUES (?, now())", hmac);
    try {
      worker.runOnce();
    } finally {
      jdbc.update("DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", hmac);
    }

    assertThat(gateway.sentBatchIds()).doesNotContain(noticeId);
    assertThat(outboxStatus(noticeId)).isEqualTo("CANCELLED");
    assertThat(notice(noticeId).get("status")).isEqualTo("CANCELLED");
    assertThat(notice(noticeId).get("sent_at")).isNull();
    assertThat(notice(noticeId).get("failed_at")).isNull();
  }

  /** 수신 거부를 판정할 수 없으면(HMAC·DB 실패) 거부 없음으로 보지 않는다: 보내지 않고 다시 시도로 둔다. */
  @Test
  void 수신_거부_조회가_실패하면_보내지_않고_다시_시도한다() {
    SmsGateway never = mock(SmsGateway.class);
    SmsOptOuts failing = mock(SmsOptOuts.class);
    when(failing.isOptedOut(any())).thenThrow(new IllegalStateException("HMAC 실패"));
    UUID noticeId = enqueue();

    workerWith(recipients, failing, never).runOnce();

    verifyNoInteractions(never);
    assertThat(outboxStatus(noticeId)).isEqualTo("PENDING");
    assertThat(notice(noticeId).get("status")).isEqualTo("REQUESTED");
  }

  /**
   * F-20: 문자 그만 받기가 같은 번호로 초대된 자리의 번호를 비운 뒤 미뤄 둔 문자가 돌면, 번호 없음(최종 실패 아님·통지 발송 요청됨)이 아니라 수신 거부로 보내기
   * 전 취소한다(03 K). 보낸 쪽 한 줄이 "곧 보낼게요"에 멈추지 않는다. 링크가 받은 번호가 거부가 아니면 예전처럼 번호 없음으로 끝난다.
   */
  @Test
  void 그만_받기로_번호가_비워진_초대_자리의_미룬_문자는_보내기_전_취소로_끝낸다() {
    String phone = "010-2222-0303";
    String hmac = phoneHmacs.phoneHmac(phone);
    recipients.seedRecipient(party, new Recipient.InviteeWithoutPhone());
    UUID optedOut = enqueueWithLink(inviteLinkFor(hmac));
    jdbc.update("INSERT INTO state.sms_opt_out (phone_hmac, created_at) VALUES (?, now())", hmac);
    try {
      worker.runOnce();
    } finally {
      jdbc.update("DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", hmac);
    }

    assertThat(gateway.sentBatchIds()).doesNotContain(optedOut);
    assertThat(outboxStatus(optedOut)).isEqualTo("CANCELLED");
    assertThat(notice(optedOut).get("status")).isEqualTo("CANCELLED");
    assertThat(notice(optedOut).get("failed_at")).isNull();

    // 거부가 아닌 번호의 링크면 예전과 같다(줄은 실패, 통지는 발송 요청됨)
    UUID notOptedOut = enqueueWithLink(inviteLinkFor(phoneHmacs.phoneHmac("010-2222-0404")));
    worker.runOnce();

    assertThat(outboxStatus(notOptedOut)).isEqualTo("FAILED");
    assertThat(notice(notOptedOut).get("status")).isEqualTo("REQUESTED");
  }

  /** 이 호실·자리의 유효한 초대 링크. 받은 번호의 HMAC을 함께 둔다(V23). */
  private UUID inviteLinkFor(String phoneHmac) {
    UUID member = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        member);
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO link (id, room_record_id, kind, party_id, token_hash, issued_by_member_id,
          phone_hmac, created_at, version)
        VALUES (?, ?, 'INVITE', ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        party,
        "hash-" + id,
        member,
        phoneHmac);
    return id;
  }

  private UUID enqueueWithLink(UUID linkId) {
    return transaction.execute(status ->
        noticeOutbox.enqueueSms(
            new SmsNoticeCommand(room, party, NoticeKind.REQUEST, null, linkId)));
  }

  /** 번호가 없으면 수신 거부를 묻지 않고, 거부가 아니면 그 번호로 보낸다. */
  @Test
  void 수신_거부는_보낼_번호가_있을_때만_묻고_거부가_아니면_보낸다() {
    SmsOptOuts optOuts = mock(SmsOptOuts.class);
    when(optOuts.isOptedOut("01012345678")).thenReturn(false);
    UUID sent = enqueue();

    workerWith(recipients, optOuts, gateway).runOnce();

    assertThat(gateway.sentBatchIds()).contains(sent);
    verify(optOuts).isOptedOut("01012345678");

    recipients.seedRecipient(party, new Recipient.InviteeWithoutPhone());
    SmsOptOuts unused = mock(SmsOptOuts.class);
    enqueue();
    workerWith(recipients, unused, gateway).runOnce();
    verifyNoInteractions(unused);
  }

  @Test
  void 문자_방식을_읽을_수_없으면_작업자를_만들지_않는다() {
    for (String bad : List.of("", "DISABLED", "unknown")) {
      assertThatThrownBy(() -> workerWith(recipients, gateway, bad))
          .as(bad)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("app.sms.mode");
    }
  }

  @Test
  void 발송_중에는_나머지_문자가_PENDING으로_남는다() throws Exception {
    UUID first = enqueue();
    UUID second = enqueue();
    CountDownLatch sending = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    OutboxWorker blockedWorker =
        new OutboxWorker(
            outboxRepository,
            noticeRepository,
            inviteLinks,
            linkAddresses,
            recipients,
            smsOptOuts,
            new SmsGateway() {
              @Override
              public SmsSendResult send(SmsMessage message) {
                sending.countDown();
                awaitThen(release, () -> {});
                return gateway.send(message);
              }

              // 아웃박스 작업자는 전달 결과를 묻지 않는다. 불리면 이 테스트가 모르는 경로라 바로 드러나게 한다
              @Override
              public Map<UUID, DeliveryOutcome> queryResults(List<DeliveryQuery> queries) {
                throw new UnsupportedOperationException("아웃박스 작업자는 전달 결과를 묻지 않음");
              }
            },
            clock,
            transactionManager,
            50,
            List.of(Duration.ofMinutes(1)),
            Duration.ofDays(3),
            deliveryPollSchedule,
            sendGate,
            "fake");
    CompletableFuture<Integer> result = CompletableFuture.supplyAsync(blockedWorker::runOnce);
    try {
      assertThat(sending.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(List.of(outboxStatus(first), outboxStatus(second)))
          .containsExactlyInAnyOrder("SENDING", "PENDING");
    } finally {
      release.countDown();
      result.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void 작업자_둘이_동시에_돌아도_같은_줄을_두_번_보내지_않는다() throws Exception {
    List<UUID> ids = new ArrayList<>();
    for (int i = 0; i < 30; i++) {
      ids.add(enqueue());
    }
    CountDownLatch start = new CountDownLatch(1);
    CompletableFuture<Void> first =
        CompletableFuture.runAsync(() -> awaitThen(start, worker::runOnce));
    CompletableFuture<Void> second =
        CompletableFuture.runAsync(() -> awaitThen(start, worker::runOnce));
    start.countDown();
    CompletableFuture.allOf(first, second).get();
    worker.runOnce();

    assertThat(gateway.sentBatchIds()).containsExactlyInAnyOrderElementsOf(ids);
  }

  @Test
  void 작업자를_끄면_예약_실행_부품이_없다() {
    assertThat(context.getBeanNamesForType(OutboxPoller.class)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"SENT", "UNKNOWN", "REJECTED", "RETRY", "NOT_SENT", "HELD"})
  void 보낸_결과를_결과별로_센다(String outcome) {
    String result =
        Map.of(
                "SENT", "sent",
                "UNKNOWN", "unknown",
                "REJECTED", "rejected",
                "RETRY", "retry",
                "NOT_SENT", "not_sent",
                "HELD", "held")
            .get(outcome);
    gateway.respondWith(SmsSendResult.Outcome.valueOf(outcome));
    enqueue();
    double before = sendResult(result);

    worker.runOnce();

    assertThat(sendResult(result)).isGreaterThanOrEqualTo(before + 1);
  }

  @Test
  void 기한이_지나_포기한_문자는_gave_up으로_센다() {
    gateway.respondWith(SmsSendResult.Outcome.RETRY);
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    double before = sendResult("gave_up");

    worker.runOnce();

    assertThat(outboxStatus(noticeId)).isEqualTo("FAILED");
    assertThat(sendResult("gave_up")).isGreaterThanOrEqualTo(before + 1);
  }

  @Test
  void 이미_끝난_줄을_다시_돌면_결과를_세지_않는다() {
    enqueue();
    worker.runOnce();
    double before = sendResult("sent");

    worker.runOnce();

    assertThat(sendResult("sent")).isEqualTo(before);
  }

  @Test
  void 보낼_시각이_지난_대기_줄만_적체로_세고_가장_오래_기다린_시간을_낸다() {
    UUID noticeId = enqueue();
    moveDue(noticeId, "- INTERVAL '2 hours'");
    double due = meters.get("homestamp.sms.outbox.due").gauge().value();
    assertThat(meters.get("homestamp.sms.outbox.oldest.due.seconds").gauge().value())
        .isGreaterThanOrEqualTo(2 * 3600 - 60);

    // 밤·한도로 미룬 줄(보낼 시각이 아직)은 밀린 것이 아니라 세지 않는다
    moveDue(noticeId, "+ INTERVAL '2 hours'");

    assertThat(meters.get("homestamp.sms.outbox.due").gauge().value()).isEqualTo(due - 1);
  }

  private void moveDue(UUID noticeId, String offset) {
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP " + offset + " WHERE dedupe_key = ?",
        "sms:" + noticeId);
  }

  @Test
  void 앱이_켜지면_결과별_카운터가_모두_0부터_있다() {
    // 처음 생긴 카운터의 첫 표본이 이미 1이면 Prometheus increase가 그 한 건을 놓친다(#808 리뷰)
    for (String result :
        List.of("sent", "unknown", "rejected", "held", "retry", "not_sent", "gave_up")) {
      assertThat(meters.find(OutboxWorker.SEND_RESULT).tag("result", result).counter())
          .as(result)
          .isNotNull();
    }
  }

  @Test
  void 결과_저장이_롤백되면_결과를_세지_않는다() {
    UUID noticeId = enqueue();
    jdbc.update(
        "UPDATE outbox SET created_at = CURRENT_TIMESTAMP - INTERVAL '3 days' WHERE dedupe_key = ?",
        "sms:" + noticeId);
    RecipientDirectory failingRecipients = mock(RecipientDirectory.class);
    when(failingRecipients.resolve(party)).thenThrow(new IllegalStateException("조회 실패"));
    var meters = new SimpleMeterRegistry();
    jdbc.execute(
        "ALTER TABLE state.notice ADD CONSTRAINT test_reject_failed CHECK (status <> 'FAILED') NOT VALID");
    try {
      new OutboxWorker(
              outboxRepository,
              noticeRepository,
              inviteLinks,
              linkAddresses,
              failingRecipients,
              smsOptOuts,
              gateway,
              clock,
              transactionManager,
              50,
              List.of(Duration.ofMinutes(1)),
              Duration.ofDays(3),
              deliveryPollSchedule,
              sendGate,
              "fake",
              phone -> true,
              sendHold,
              null,
              meters)
          .runOnce();

      assertThat(outboxStatus(noticeId)).isEqualTo("SENDING");
      assertThat(meters.find(OutboxWorker.SEND_RESULT).counters())
          .allSatisfy(counter -> assertThat(counter.count()).isZero());
    } finally {
      jdbc.execute("ALTER TABLE state.notice DROP CONSTRAINT test_reject_failed");
    }
  }

  private double sendResult(String result) {
    var counter = meters.find(OutboxWorker.SEND_RESULT).tag("result", result).counter();
    return counter == null ? 0 : counter.count();
  }

  private SmsNoticeCommand command() {
    return new SmsNoticeCommand(room, party, NoticeKind.REQUEST, null, null);
  }

  private UUID request(String status) {
    return request(status, "END_REQUEST");
  }

  /** 대상 없는 종류의 요청. 같은 종류의 기다림은 호실마다 하나다(ux_response_request_waiting). */
  private UUID request(String status, String kind) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,
          created_at, version)
        VALUES (?, ?, ?, 'TENANT', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        kind,
        status);
    return id;
  }

  private UUID enqueue(NoticeKind kind, UUID requestId) {
    return transaction.execute(status ->
        noticeOutbox.enqueueSms(new SmsNoticeCommand(room, party, kind, requestId, null)));
  }

  private UUID enqueue() {
    return transaction.execute(status -> noticeOutbox.enqueueSms(command()));
  }

  /** 기한 설정만 다른 보내기 작업자(설정을 바꾼 뒤 띄운 앱). */
  private OutboxWorker sender(Duration giveUpAfter) {
    return new OutboxWorker(
        outboxRepository,
        noticeRepository,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        giveUpAfter,
        deliveryPollSchedule,
        sendGate,
        "fake");
  }

  private static Instant time(Map<String, Object> row, String column) {
    return ((Timestamp) row.get(column)).toInstant();
  }

  private Map<String, Object> notice(UUID id) {
    return jdbc.queryForMap("SELECT * FROM notice WHERE id = ?", id);
  }

  private String outboxStatus(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + noticeId);
  }

  private int count(String table, String where, Object arg) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE " + where, Integer.class, arg);
  }

  private static void awaitThen(CountDownLatch latch, Runnable action) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    action.run();
  }
}
