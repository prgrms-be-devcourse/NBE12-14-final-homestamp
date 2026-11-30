package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsMessage;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.service.InMemoryRecipientDirectory;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.LinkAddresses;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
 * 문자 모으기(03 1-4 "문자 모으기", 04 4-2, NOTI-1): 같은 호실·같은 받는 회원에게 보낼 시각이 된 요청 문자는 한 통으로 보내고, 통지는 따로 남아 같은
 * 업체 메시지 ID·묶음 ID를 가진다. 진짜 PostgreSQL의 {@code SKIP LOCKED}·잠금으로 돌리고 테스트 트랜잭션으로 감싸지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false",
      "app.sms.send-gate.enabled=true"
    })
@ActiveProfiles("test")
class OutboxCollectTest {

  @TestConfiguration
  static class RecipientsConfig {
    @Bean
    @Primary
    InMemoryRecipientDirectory collectRecipientDirectory() {
      return new InMemoryRecipientDirectory();
    }
  }

  @Autowired private NoticeOutbox noticeOutbox;
  @Autowired private InMemoryRecipientDirectory recipients;
  @Autowired private OutboxRepository outboxRepository;
  @Autowired private NoticeRepository noticeRepository;
  @Autowired private InviteLinks inviteLinks;
  @Autowired private LinkAddresses linkAddresses;
  @Autowired private SmsOptOuts smsOptOuts;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private DeliveryPollSchedule deliveryPollSchedule;
  @Autowired private SmsSendGate sendGate;
  @Autowired private com.chilsuitjo.back.notification.service.SmsSendHold sendHold;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;

  private static final java.util.concurrent.atomic.AtomicInteger DAY =
      new java.util.concurrent.atomic.AtomicInteger();
  private final SmsGateway gateway = mock(SmsGateway.class);
  // 낮 시각에 날마다 다른 날로 보내 밤 보류·다른 테스트의 한도 사용에 닿지 않게
  private Clock clock;
  private UUID room;
  private UUID member;

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM sms_send_hold");
    recipients.reset();
    clock =
        Clock.fixed(
            java.time.Instant.parse("2031-01-01T03:00:00Z")
                .plus(Duration.ofDays(DAY.incrementAndGet())),
            java.time.ZoneOffset.UTC);
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES ('9999999997', '테스트', '모으기동')"
            + " ON CONFLICT DO NOTHING");
    room = room();
    member = party(room, "LANDLORD");
    recipients.seedRecipient(
        member, new Recipient.VerifiedMember(UUID.randomUUID(), "01055556666"));
    doAnswer(call -> SmsSendResult.sent("m-" + call.<SmsMessage>getArgument(0).batchLeadId()))
        .when(gateway)
        .send(any());
  }

  @Test
  void 같은_호실_같은_받는_회원의_요청_문자는_한_통으로_보내고_통지는_따로_같은_묶음으로_남는다() {
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID second = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    UUID renotify = enqueue(room, member, NoticeKind.RENOTIFY, request(room, "AMOUNT_CONFIRM"));
    long totalBefore = counted("sms-total");

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(1)).send(sent.capture());
    SmsMessage message = sent.getValue();
    assertThat(message.batchLeadId()).isEqualTo(first);
    assertThat(message.text()).startsWith("[홈스탬프] 확인할 일 3건이 있어요.\n").contains("/r/" + first);
    for (UUID id : List.of(first, second, renotify)) {
      Map<String, Object> notice = notice(id);
      assertThat(notice.get("status")).as(id.toString()).isEqualTo("SENT");
      assertThat(notice.get("provider_message_id")).isEqualTo("m-" + first);
      assertThat(notice.get("batch_lead_id")).isEqualTo(first);
      assertThat(notice.get("delivery_check_due_at")).isNotNull();
      assertThat(outboxStatus(id)).isEqualTo("DONE");
    }
    // 한도는 보낸 문자 수로 센다(모은 문자는 한 통, 03 K "한도")
    assertThat(counted("sms-total") - totalBefore).isEqualTo(1);
  }

  @Test
  void 하나뿐이면_지금처럼_그_요청의_문자로_보낸다() {
    UUID only = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway).send(sent.capture());
    assertThat(sent.getValue().text()).startsWith("[홈스탬프] 확인 요청이 왔어요.\n");
    assertThat(notice(only).get("batch_lead_id")).isEqualTo(only);
  }

  @Test
  void 정산_끝내기와_다른_호실과_다른_받는_자리와_아직_보낼_시각이_아닌_줄은_모으지_않는다() {
    UUID lead = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    // 정산 끝내기는 언제나 자기 문자(03 6-6 7번)
    UUID settleFinish = enqueue(room, member, NoticeKind.REQUEST, request(room, "SETTLE_FINISH"));
    // 같은 회원이어도 다른 호실
    UUID otherRoom = room();
    UUID otherRoomParty = party(otherRoom, "LANDLORD");
    recipients.seedRecipient(
        otherRoomParty, new Recipient.VerifiedMember(UUID.randomUUID(), "01055556666"));
    UUID elsewhere =
        enqueue(otherRoom, otherRoomParty, NoticeKind.REQUEST, request(otherRoom, "END_REQUEST"));
    // 보낼 시각이 아직 아닌 줄(밤·한도로 미뤄짐)
    UUID later = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = ? WHERE dedupe_key = ?",
        java.sql.Timestamp.from(clock.instant().plus(Duration.ofHours(1))),
        "sms:" + later);

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(3)).send(sent.capture());
    assertThat(sent.getAllValues())
        .extracting(SmsMessage::batchLeadId)
        .containsExactlyInAnyOrder(lead, settleFinish, elsewhere);
    assertThat(sent.getAllValues()).allSatisfy(m -> assertThat(m.text()).doesNotContain("건이 있어요"));
    assertThat(notice(later).get("status")).isEqualTo("REQUESTED");
    assertThat(outboxStatus(later)).isEqualTo("PENDING");
  }

  @Test
  void 가입_전_상대와_링크를_담은_문자는_모으지_않는다() {
    UUID invitee = party(room, "TENANT");
    recipients.seedRecipient(invitee, new Recipient.Invitee("01077778888"));
    UUID a = enqueue(room, invitee, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID b = enqueue(room, invitee, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(2)).send(sent.capture());
    assertThat(sent.getAllValues())
        .extracting(SmsMessage::batchLeadId)
        .containsExactlyInAnyOrder(a, b);
  }

  @Test
  void 업체가_받지_않았으면_모은_줄이_모두_다시_시도로_돌아가고_한도는_한_번만_되돌린다() {
    doReturn(SmsSendResult.notSent()).when(gateway).send(any());
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID second = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    long totalBefore = counted("sms-total");

    worker().runOnce();

    verify(gateway, times(1)).send(any());
    for (UUID id : List.of(first, second)) {
      assertThat(outboxStatus(id)).isEqualTo("PENDING");
      assertThat(notice(id).get("status")).isEqualTo("REQUESTED");
    }
    assertThat(counted("sms-total")).isEqualTo(totalBefore);
  }

  @Test
  void 설정_오류면_모은_줄이_모두_대기로_남고_전체_보류가_걸린다() {
    doReturn(SmsSendResult.held()).when(gateway).send(any());
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID second = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));

    worker().runOnce();

    verify(gateway, times(1)).send(any());
    for (UUID id : List.of(first, second)) {
      assertThat(outboxStatus(id)).isEqualTo("PENDING");
      assertThat(notice(id).get("status")).isEqualTo("REQUESTED");
    }
    try {
      assertThat(
              jdbc.queryForObject(
                  "SELECT reason FROM sms_send_hold WHERE released_at IS NULL", String.class))
          .isEqualTo("PROVIDER_CONFIG");
    } finally {
      jdbc.update("DELETE FROM sms_send_hold");
    }
  }

  @Test
  void 업체가_거절하면_모은_통지가_모두_최종_실패이고_결과_모름이면_모두_보낸_것으로_본다() {
    doReturn(SmsSendResult.rejected()).when(gateway).send(any());
    UUID a = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID b = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));

    worker().runOnce();

    for (UUID id : List.of(a, b)) {
      assertThat(notice(id).get("status")).isEqualTo("FAILED");
      assertThat(outboxStatus(id)).isEqualTo("DONE");
    }

    doReturn(SmsSendResult.unknown()).when(gateway).send(any());
    UUID c = enqueue(room, member, NoticeKind.REQUEST, request(room, "AMOUNT_CONFIRM"));
    UUID d = enqueue(room, member, NoticeKind.REQUEST, request(room, "RECEIPT_CONFIRM"));

    worker().runOnce();

    verify(gateway, times(2)).send(any());
    for (UUID id : List.of(c, d)) {
      // 결과 모름은 다시 보내지 않는다(04 4-2). 묶음 ID는 이끄는 통지
      assertThat(notice(id).get("status")).isEqualTo("SENT");
      assertThat(notice(id).get("batch_lead_id")).isEqualTo(c);
      assertThat(outboxStatus(id)).isEqualTo("DONE");
    }
  }

  @Test
  void 한_통에는_스무_건까지만_모으고_남은_줄은_따로_나간다() {
    List<UUID> ids = new java.util.ArrayList<>();
    for (int i = 0; i < 20 + 1; i++) {
      // 같은 종류의 기다림은 대상마다 하나라(ux_response_request_waiting) 답한 요청으로 둔다. 작업자는 지금 요청 상태를 보지 않는다
      UUID requestId = request(room, "END_REQUEST");
      jdbc.update("UPDATE response_request SET status = 'ANSWERED' WHERE id = ?", requestId);
      ids.add(enqueue(room, member, NoticeKind.RENOTIFY, requestId));
    }

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(2)).send(sent.capture());
    assertThat(sent.getAllValues().get(0).text()).startsWith("[홈스탬프] 확인할 일 20건이 있어요.");
    assertThat(sent.getAllValues().get(1).text()).doesNotContain("건이 있어요");
    assertThat(ids).allSatisfy(id -> assertThat(notice(id).get("status")).isEqualTo("SENT"));
  }

  @Test
  void 다른_작업자가_잡은_줄은_건너뛰고_그_줄은_그_작업자가_따로_보낸다() throws Exception {
    UUID lead = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID taken = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = next_attempt_at - interval '1 second' WHERE dedupe_key"
            + " = ?",
        "sms:" + lead);
    java.util.concurrent.CountDownLatch locked = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    Thread other =
        new Thread(() ->
            transaction.executeWithoutResult(status -> {
              jdbc.queryForList(
                  "SELECT id FROM outbox WHERE dedupe_key = ? FOR UPDATE", "sms:" + taken);
              locked.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }));
    other.start();
    locked.await();
    try {
      // 이끄는 줄만 가져가 보내게 한 번에 한 줄로
      worker(1).runOnce();
    } finally {
      release.countDown();
      other.join();
    }

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(1)).send(sent.capture());
    assertThat(sent.getValue().batchLeadId()).isEqualTo(lead);
    assertThat(sent.getValue().text()).doesNotContain("건이 있어요");
    assertThat(outboxStatus(taken)).isEqualTo("PENDING");
    assertThat(notice(taken).get("status")).isEqualTo("REQUESTED");
  }

  private OutboxWorker worker() {
    return worker(50);
  }

  private OutboxWorker worker(int batchSize) {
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
        batchSize,
        List.of(Duration.ofMinutes(1)),
        // 줄은 실제 시각에 넣고 작업자는 뒤의 고정 시각이라 포기 기한에 닿지 않게
        Duration.ofDays(36500),
        deliveryPollSchedule,
        sendGate,
        "fake",
        sendHold);
  }

  private UUID room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999997', '모으기 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
  }

  private UUID party(UUID roomId, String side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, status, created_at, version)
        VALUES (?, ?, ?, 'INVITED', CURRENT_TIMESTAMP, 0)
        """,
        id,
        roomId,
        side);
    return id;
  }

  private UUID request(UUID roomId, String kind) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,
          created_at, version)
        VALUES (?, ?, ?, 'TENANT', 'WAITING', CURRENT_TIMESTAMP, 0)
        """,
        id,
        roomId,
        kind);
    return id;
  }

  private UUID enqueue(UUID roomId, UUID recipient, NoticeKind kind, UUID requestId) {
    return transaction.execute(status ->
        noticeOutbox.enqueueSms(new SmsNoticeCommand(roomId, recipient, kind, requestId, null)));
  }

  private long counted(String key) {
    Long sum =
        jdbc.queryForObject(
            "SELECT coalesce(sum(count), 0) FROM rate_counter WHERE counter_key = ?",
            Long.class,
            key);
    return sum == null ? 0 : sum;
  }

  private Map<String, Object> notice(UUID id) {
    return jdbc.queryForMap("SELECT * FROM notice WHERE id = ?", id);
  }

  private String outboxStatus(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + noticeId);
  }
}
