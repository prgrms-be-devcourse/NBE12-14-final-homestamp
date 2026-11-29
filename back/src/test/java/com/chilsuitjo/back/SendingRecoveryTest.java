package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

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
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.service.DeliveryResultPoller;
import com.chilsuitjo.back.notification.service.InMemoryRecipientDirectory;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.LinkAddresses;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.SendingRecovery;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
 * 멈춘 문자 줄 맞추기(OPS-1, 04 4-2). 가져간 뒤 앱이 멈춰 {@code SENDING}으로 남은 줄은 다시 보내지 않고 결과 모름으로 맞춘 뒤 전달 결과 조회로
 * 이어진다. 실제 DB와 작업자로 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false"
    })
@ActiveProfiles("test")
class SendingRecoveryTest {

  @TestConfiguration
  static class RecipientsConfig {
    @Bean
    @Primary
    InMemoryRecipientDirectory testRecipientDirectory() {
      return new InMemoryRecipientDirectory();
    }
  }

  @Autowired private NoticeOutbox noticeOutbox;
  @Autowired private SendingRecovery recovery;
  @Autowired private DeliveryResultPoller poller;
  @Autowired private FakeSmsGateway gateway;
  @Autowired private InMemoryRecipientDirectory recipients;
  @Autowired private InviteLinks inviteLinks;
  @Autowired private LinkAddresses linkAddresses;
  @Autowired private SmsOptOuts smsOptOuts;
  @Autowired private OutboxRepository outboxRepository;
  @Autowired private NoticeRepository noticeRepository;
  @Autowired private DeliveryPollSchedule deliveryPollSchedule;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SmsSendGate sendGate;

  private UUID room;
  private UUID party;

  @BeforeEach
  void setUp() {
    gateway.reset();
    recipients.reset();
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES ('9999999998', '테스트', '아웃박스동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999998', '복구 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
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
    recipients.seedRecipient(party, new Recipient.Invitee("01012345678"));
  }

  @Test
  void 가져간_뒤_멈춘_줄은_다시_보내지_않고_결과_모름으로_맞춘_뒤_조회로_전달을_확인한다() {
    UUID notice = sendingTakenAgo(Duration.ofMinutes(11));

    assertThat(recovery.runOnce(100)).isGreaterThanOrEqualTo(1);

    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
    assertThat(outboxStatus(notice)).isEqualTo("DONE");
    Map<String, Object> row = notice(notice);
    assertThat(row).containsEntry("status", "SENT").containsEntry("batch_lead_id", notice);
    assertThat(row.get("provider_message_id")).isNull();
    assertThat(time(row, "delivery_check_due_at"))
        .isEqualTo(time(row, "sent_at").plus(Duration.ofDays(3)));
    assertThat(row.get("delivered_at")).isNull();

    // 다시 돌려도 바뀌지 않는다
    recovery.runOnce(100);
    assertThat(notice(notice).get("sent_at")).isEqualTo(row.get("sent_at"));

    // 가짜 발송기는 묶음 ID로 답해 조회가 이어지는 것만 본다. 솔라피(#467)는 메시지 ID가 없으면 묻지 않아 기한 뒤 최종 실패다
    gateway.respondDelivery(notice, DeliveryOutcome.DELIVERED);
    jdbc.update(
        "UPDATE notice SET next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?",
        notice);
    poller.runOnce(500);
    assertThat(notice(notice)).containsEntry("status", "DELIVERED");
  }

  @Test
  void 방금_가져간_줄과_보낼_차례를_기다리는_줄은_건드리지_않는다() {
    UUID fresh = sendingTakenAgo(Duration.ofMinutes(2));
    UUID pending = enqueue();

    recovery.runOnce(100);

    assertThat(outboxStatus(fresh)).isEqualTo("SENDING");
    assertThat(notice(fresh)).containsEntry("status", "REQUESTED");
    assertThat(outboxStatus(pending)).isEqualTo("PENDING");
    assertThat(notice(pending)).containsEntry("status", "REQUESTED");
  }

  @Test
  void 늦게_온_결과로_통지가_이미_앞으로_갔으면_줄만_끝내고_통지는_그대로다() {
    UUID notice = sendingTakenAgo(Duration.ofMinutes(30));
    jdbc.update(
        "UPDATE notice SET status = 'FAILED', failed_at = CURRENT_TIMESTAMP WHERE id = ?", notice);

    recovery.runOnce(100);

    assertThat(outboxStatus(notice)).isEqualTo("DONE");
    assertThat(notice(notice)).containsEntry("status", "FAILED");
    assertThat(notice(notice).get("sent_at")).isNull();
  }

  @Test
  void 호실이_지워져_통지가_없으면_줄만_끝낸다() {
    UUID notice = sendingTakenAgo(Duration.ofMinutes(30));
    // 호실 삭제는 통지를 CASCADE로 지우고 아웃박스는 FK가 없어 남는다. 그 끝만 만든다
    jdbc.update("DELETE FROM notice WHERE id = ?", notice);

    recovery.runOnce(100);

    assertThat(outboxStatus(notice)).isEqualTo("DONE");
  }

  @Test
  void 작업자는_가져간_시각을_적어_밀린_줄을_늦게_가져가도_멈춘_줄로_보지_않는다() throws Exception {
    UUID notice = enqueue();
    // 보낼 시각이 한 시간 전인 밀린 줄
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 hour' WHERE dedupe_key = ?",
        "sms:" + notice);
    AtomicReference<Instant> takenAt = new AtomicReference<>();
    AtomicReference<Integer> recoveredWhileSending = new AtomicReference<>();
    SmsGateway probing =
        new SmsGateway() {
          @Override
          public SmsSendResult send(SmsMessage message) {
            takenAt.set(
                jdbc.queryForObject(
                        "SELECT next_attempt_at FROM outbox WHERE dedupe_key = ?",
                        Timestamp.class,
                        "sms:" + notice)
                    .toInstant());
            // 업체 호출 중에 복구가 돌아도 이 줄은 가로채지 않는다
            recoveredWhileSending.set(
                CompletableFuture.supplyAsync(() -> recovery.runOnce(100)).join());
            return gateway.send(message);
          }

          @Override
          public Map<UUID, DeliveryOutcome> queryResults(
              List<com.chilsuitjo.back.notification.dto.DeliveryQuery> queries) {
            throw new UnsupportedOperationException();
          }
        };
    Instant before = Instant.now().minusSeconds(1);

    worker(probing).runOnce();

    assertThat(takenAt.get()).isAfter(before);
    assertThat(gateway.sentBatchIds()).containsExactly(notice);
    assertThat(notice(notice)).containsEntry("status", "SENT");
    assertThat(notice(notice).get("provider_message_id")).isEqualTo("fake-" + notice);
    assertThat(outboxStatus(notice)).isEqualTo("DONE");
  }

  @Test
  void 복구_둘이_겹쳐도_한_줄을_한_번만_맞춘다() throws Exception {
    UUID notice = sendingTakenAgo(Duration.ofMinutes(20));

    CompletableFuture<Integer> a = CompletableFuture.supplyAsync(() -> recovery.runOnce(100));
    CompletableFuture<Integer> b = CompletableFuture.supplyAsync(() -> recovery.runOnce(100));
    int settled = a.get(30, TimeUnit.SECONDS) + b.get(30, TimeUnit.SECONDS);

    assertThat(settled).isGreaterThanOrEqualTo(1);

    assertThat(outboxStatus(notice)).isEqualTo("DONE");
    assertThat(notice(notice)).containsEntry("status", "SENT");
    assertThat(gateway.sentBatchIds()).doesNotContain(notice);
  }

  @Test
  void 업체_호출_중_복구가_먼저_맞추면_늦게_끝난_작업자는_줄을_되살리지_않는다() {
    UUID notice = enqueue();
    SmsGateway slow =
        new SmsGateway() {
          @Override
          public SmsSendResult send(SmsMessage message) {
            // 이 작업자가 멈춘 것처럼 오래 지났고, 그사이 복구가 결과 모름으로 맞췄다
            jdbc.update(
                "UPDATE outbox SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '20 minutes'"
                    + " WHERE dedupe_key = ?",
                "sms:" + notice);
            CompletableFuture.supplyAsync(() -> recovery.runOnce(100)).join();
            gateway.send(message);
            // 업체에 닿지 못했다고 늦게 돌아와도 다시 시도(PENDING)로 되살리지 않는다
            return SmsSendResult.retry();
          }

          @Override
          public Map<UUID, DeliveryOutcome> queryResults(
              List<com.chilsuitjo.back.notification.dto.DeliveryQuery> queries) {
            throw new UnsupportedOperationException();
          }
        };

    worker(slow).runOnce();

    assertThat(outboxStatus(notice)).isEqualTo("DONE");
    assertThat(notice(notice)).containsEntry("status", "SENT");
    assertThat(gateway.sentBatchIds()).containsExactly(notice);
    // 다음 작업자 실행에서도 다시 보내지 않는다
    worker(gateway).runOnce();
    assertThat(gateway.sentBatchIds()).containsExactly(notice);
  }

  // ---- 돕는 것 ----

  private UUID enqueue() {
    return transaction.execute(status ->
        noticeOutbox.enqueueSms(new SmsNoticeCommand(room, party, NoticeKind.REQUEST, null, null)));
  }

  /** 작업자가 가져가 SENDING을 커밋한 뒤 멈춘 줄: 가져간 시각이 {@code ago} 전이다. */
  private UUID sendingTakenAgo(Duration ago) {
    UUID notice = enqueue();
    jdbc.update(
        "UPDATE outbox SET status = 'SENDING', attempts = 1, next_attempt_at = ? WHERE dedupe_key = ?",
        Timestamp.from(Instant.now().minus(ago)),
        "sms:" + notice);
    return notice;
  }

  private OutboxWorker worker(SmsGateway sender) {
    return new OutboxWorker(
        outboxRepository,
        noticeRepository,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        sender,
        Clock.systemUTC(),
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        "fake");
  }

  private String outboxStatus(UUID notice) {
    return jdbc.queryForObject(
        "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + notice);
  }

  private Map<String, Object> notice(UUID notice) {
    return jdbc.queryForMap(
        "SELECT status, sent_at, delivered_at, provider_message_id, batch_lead_id,"
            + " delivery_check_due_at FROM notice WHERE id = ?",
        notice);
  }

  private static Instant time(Map<String, Object> row, String column) {
    return ((Timestamp) row.get(column)).toInstant();
  }
}
