package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsMessage;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.rule.DeliveryOutcome;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.service.InMemoryRecipientDirectory;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.LinkAddresses;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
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
  @Autowired private com.chilsuitjo.back.notification.service.SendingRecovery recovery;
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
  @Autowired private com.chilsuitjo.back.notification.repository.FakeSmsGateway fakeGateway;
  @Autowired private com.chilsuitjo.back.notification.service.DeliveryResultPoller poller;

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
      // 보내기 전에 남긴 묶음은 지운다(다음 시도는 다른 묶음일 수 있음)
      assertThat(notice(id).get("batch_lead_id")).isNull();
    }
    assertThat(counted("sms-total")).isEqualTo(totalBefore);
  }

  @Test
  void 다시_시도를_기다리는_줄은_구간_안이어도_그_간격이_지나기_전에는_모으지_않는다() {
    Instant t = clock.instant();
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID backoff = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    UUID fresh = enqueue(room, member, NoticeKind.REQUEST, request(room, "AMOUNT_CONFIRM"));
    due(first, t);
    due(backoff, t.plusSeconds(60));
    due(fresh, t.plusSeconds(60));
    jdbc.update("UPDATE outbox SET attempts = 1 WHERE dedupe_key = ?", "sms:" + backoff);

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(1)).send(sent.capture());
    assertThat(sent.getValue().text()).startsWith("[홈스탬프] 확인할 일 2건이 있어요.");
    assertThat(outboxStatus(backoff)).isEqualTo("PENDING");
    assertThat(notice(fresh).get("batch_lead_id")).isEqualTo(first);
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
      // 보낼 때 거절은 혼자 나간 문자와 같이 원인을 적지 않는다(#673 교차 5, 운영 원인은 전달 결과에서만 옴)
      assertThat(notice(id).get("failure_cause")).isNull();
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
      // 대상 없는 제안은 기다림 유니크(ux_proposal_waiting, 대상 NULL끼리 겹치지 않음)에 걸리지 않아 여러 건 연다
      ids.add(enqueue(room, member, NoticeKind.RENOTIFY, request(room, "PROPOSAL")));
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

  @Test
  void 영초_삼십초_육십초에_생긴_요청은_첫_줄이_보낼_때_한_통이다() {
    Instant t = clock.instant();
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID second = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    UUID third = enqueue(room, member, NoticeKind.RENOTIFY, request(room, "AMOUNT_CONFIRM"));
    // 넣은 시각 + 2분(06 0-1 notice.collect)
    due(first, t);
    due(second, t.plusSeconds(30));
    due(third, t.plusSeconds(60));

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(1)).send(sent.capture());
    assertThat(sent.getValue().text()).startsWith("[홈스탬프] 확인할 일 3건이 있어요.");
    assertThat(List.of(first, second, third))
        .allSatisfy(id -> assertThat(notice(id).get("batch_lead_id")).isEqualTo(first));
  }

  @Test
  void 첫_줄의_보낼_시각에서_정확히_2분까지만_모으고_넘으면_다음_묶음이다() {
    Instant t = clock.instant();
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID edge = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    UUID over = enqueue(room, member, NoticeKind.REQUEST, request(room, "AMOUNT_CONFIRM"));
    due(first, t);
    due(edge, t.plusSeconds(120));
    due(over, t.plus(Duration.ofSeconds(120, 1_000)));

    worker().runOnce();

    verify(gateway, times(1)).send(any());
    assertThat(notice(edge).get("status")).isEqualTo("SENT");
    assertThat(notice(over).get("status")).isEqualTo("REQUESTED");
    assertThat(outboxStatus(over)).isEqualTo("PENDING");
  }

  @Test
  void 작업자가_늦게_돌아도_구간은_첫_줄의_보낼_시각에서_센다() {
    Instant t = clock.instant();
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID inside = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    UUID later = enqueue(room, member, NoticeKind.REQUEST, request(room, "AMOUNT_CONFIRM"));
    due(first, t.minus(Duration.ofMinutes(10)));
    due(inside, t.minus(Duration.ofMinutes(9)));
    // 작업자 시각(t)에는 때가 됐지만 첫 줄 + 2분 밖: 지금 + 2분으로 넓히지 않는다
    due(later, t.minus(Duration.ofMinutes(7)));

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(2)).send(sent.capture());
    assertThat(sent.getAllValues().get(0).text()).startsWith("[홈스탬프] 확인할 일 2건이 있어요.");
    assertThat(sent.getAllValues().get(1).batchLeadId()).isEqualTo(later);
    assertThat(notice(inside).get("batch_lead_id")).isEqualTo(first);
  }

  @Test
  void 밤이나_전체_보류로_같은_시각에_밀린_줄은_늦게_풀려도_한_통이다() {
    Instant morning = clock.instant().minus(Duration.ofHours(5));
    List<UUID> ids = new java.util.ArrayList<>();
    for (String kind : new String[] {"END_REQUEST", "CLOSE_CONFIRM", "AMOUNT_CONFIRM"}) {
      UUID id = enqueue(room, member, NoticeKind.REQUEST, request(room, kind));
      due(id, morning);
      ids.add(id);
    }

    worker().runOnce();

    verify(gateway, times(1)).send(any());
    assertThat(ids).allSatisfy(id -> assertThat(notice(id).get("status")).isEqualTo("SENT"));
  }

  @Test
  void 그_사이_닫힌_요청의_줄은_빼고_남은_줄만_한_통이며_닫힌_줄은_자기_차례에_취소된다() {
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID closedRequest = request(room, "CLOSE_CONFIRM");
    UUID closed = enqueue(room, member, NoticeKind.REQUEST, closedRequest);
    UUID open = enqueue(room, member, NoticeKind.REQUEST, request(room, "AMOUNT_CONFIRM"));
    jdbc.update("UPDATE response_request SET status = 'ANSWERED' WHERE id = ?", closedRequest);
    due(first, clock.instant().minusSeconds(2));
    due(closed, clock.instant().minusSeconds(1));
    due(open, clock.instant());

    worker().runOnce();

    ArgumentCaptor<SmsMessage> sent = ArgumentCaptor.forClass(SmsMessage.class);
    verify(gateway, times(1)).send(sent.capture());
    assertThat(sent.getValue().text()).startsWith("[홈스탬프] 확인할 일 2건이 있어요.");
    assertThat(notice(closed).get("status")).isEqualTo("CANCELLED");
    assertThat(notice(closed).get("batch_lead_id")).isNull();
  }

  @Test
  void 모두_닫혔으면_업체를_부르지_않고_한도도_쓰지_않는다() {
    UUID requestId = request(room, "END_REQUEST");
    UUID only = enqueue(room, member, NoticeKind.REQUEST, requestId);
    jdbc.update("UPDATE response_request SET status = 'WITHDRAWN' WHERE id = ?", requestId);
    long totalBefore = counted("sms-total");

    worker().runOnce();

    verify(gateway, times(0)).send(any());
    assertThat(notice(only).get("status")).isEqualTo("CANCELLED");
    assertThat(counted("sms-total")).isEqualTo(totalBefore);
  }

  @Test
  void 업체를_부르기_전에_묶음을_DB에_남긴다() {
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID second = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    List<Object> atSend = new java.util.ArrayList<>();
    doAnswer(
            call -> {
              // 업체 호출 시점(결과를 적기 전)에 이미 두 통지 모두 같은 묶음이다: 여기서 앱이 멈춰도 복구가 묶음을 안다
              atSend.add(notice(first).get("batch_lead_id"));
              atSend.add(notice(second).get("batch_lead_id"));
              atSend.add(notice(second).get("status"));
              return SmsSendResult.unknown();
            })
        .when(gateway)
        .send(any());

    worker().runOnce();

    assertThat(atSend).containsExactly(first, first, "REQUESTED");
  }

  @Test
  void 모으기_대상만_2분_뒤로_넣고_초대와_정산_끝내기와_요청_없는_문자는_바로_넣는다() {
    NoticeOutbox delayed =
        new NoticeOutbox(noticeRepository, outboxRepository, clock, Duration.ofMinutes(2));
    Instant t = clock.instant();
    UUID collectable =
        transaction.execute(status ->
            delayed.enqueueSms(
                new SmsNoticeCommand(
                    room, member, NoticeKind.RENOTIFY, request(room, "END_REQUEST"), null)));
    UUID settleFinish =
        transaction.execute(status ->
            delayed.enqueueSms(
                new SmsNoticeCommand(
                    room, member, NoticeKind.REQUEST, request(room, "SETTLE_FINISH"), null)));
    UUID invite =
        transaction.execute(status ->
            delayed.enqueueSms(
                new SmsNoticeCommand(
                    room, member, NoticeKind.INVITE, request(room, "CLOSE_CONFIRM"), null)));
    UUID noRequest =
        transaction.execute(status ->
            delayed.enqueueSms(new SmsNoticeCommand(room, member, NoticeKind.INFO, null, null)));

    // 다시 보낸 요청 문자도 같은 판정이라 2분 뒤다(보낸 쪽 한 줄은 미룸이 아니라 "곧 보낼게요")
    UUID failed =
        transaction.execute(status ->
            delayed.enqueueSms(
                new SmsNoticeCommand(
                    room, member, NoticeKind.REQUEST, request(room, "DEFECT_CONFIRM"), null)));
    jdbc.update(
        "UPDATE state.notice SET status = 'FAILED', failed_at = now() WHERE id = ?", failed);
    UUID resent =
        transaction.execute(
            status -> delayed.enqueueResend(noticeRepository.findById(failed).orElseThrow()));
    assertThat(dueAt(resent)).isEqualTo(t.plus(Duration.ofMinutes(2)));
    assertThat(noticeRepository.findById(resent).orElseThrow().isDeferred(t)).isFalse();

    assertThat(dueAt(collectable)).isEqualTo(t.plus(Duration.ofMinutes(2)));
    assertThat(List.of(settleFinish, invite, noRequest))
        .allSatisfy(id -> assertThat(dueAt(id)).isEqualTo(t));
  }

  @Test
  void 결과를_적기_전에_멈춘_묶음은_복구가_묶음_ID를_그대로_둔다() {
    UUID first = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID second = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    jdbc.update("UPDATE notice SET batch_lead_id = ? WHERE id IN (?, ?)", first, first, second);
    jdbc.update(
        "UPDATE outbox SET status = 'SENDING', next_attempt_at = now() - interval '1 hour'"
            + " WHERE dedupe_key IN (?, ?)",
        "sms:" + first,
        "sms:" + second);

    recovery.runOnce(50);

    for (UUID id : List.of(first, second)) {
      assertThat(notice(id).get("status")).isEqualTo("SENT");
      assertThat(notice(id).get("batch_lead_id")).isEqualTo(first);
    }
  }

  @Test
  void 모은_문자가_실패해도_다시_보내기는_통지마다_따로이고_다시_보낸_문자는_새_묶음_ID다() {
    doReturn(SmsSendResult.rejected()).when(gateway).send(any());
    UUID a = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID b = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    worker().runOnce();
    for (UUID id : List.of(a, b)) {
      assertThat(notice(id).get("status")).isEqualTo("FAILED");
      assertThat(notice(id).get("batch_lead_id")).isEqualTo(a);
    }

    // 다시 보낸 문자의 묶음 ID만 본다. 자격(사슬마다 횟수, 다른 묶음 구성원)은 실제 자리·WAITING 요청·HTTP로
    // NoticeResendApiTest가 본다(D #678 7299461967 1번)
    UUID a2 =
        transaction.execute(
            status -> noticeOutbox.enqueueResend(noticeRepository.findById(a).orElseThrow()));
    UUID b2 =
        transaction.execute(
            status -> noticeOutbox.enqueueResend(noticeRepository.findById(b).orElseThrow()));

    doAnswer(call -> SmsSendResult.sent("m-" + call.<SmsMessage>getArgument(0).batchLeadId()))
        .when(gateway)
        .send(any());
    worker().runOnce();

    // 다시 보낸 두 통지는 새 실제 발송이라 새 묶음(이끄는 통지 a2)이고 처음 묶음 ID·메시지 ID와 섞이지 않는다
    for (UUID id : List.of(a2, b2)) {
      assertThat(notice(id).get("status")).as(id.toString()).isEqualTo("SENT");
      assertThat(notice(id).get("batch_lead_id")).isEqualTo(a2);
      assertThat(notice(id).get("provider_message_id")).isEqualTo("m-" + a2);
    }
    assertThat(notice(a2).get("resend_of_notice_id")).isEqualTo(a);
    assertThat(notice(b2).get("resend_of_notice_id")).isEqualTo(b);
    for (UUID id : List.of(a, b)) {
      assertThat(notice(id).get("status")).isEqualTo("FAILED");
      assertThat(notice(id).get("batch_lead_id")).isEqualTo(a);
      assertThat(notice(id).get("provider_message_id")).isNull();
    }
  }

  /**
   * 모은 문자의 전달 결과가 운영 원인 실패면 묶음의 통지 모두 같은 원인이다(확인된 것·확인되지 않은 것). 그 뒤 다시 보내기 횟수(사슬마다, 두 번째 운영 원인 실패 뒤
   * 한 번 더, 확인되지 않은 원인은 더 없음)는 실제 자리·WAITING 요청·HTTP로 {@code NoticeResendApiTest}가 본다(D #678
   * 7299461967 1번: 자리 없는 호실은 자격 판정이 늘 NOT_NOW라 여기서는 보지 않음).
   */
  @Test
  void 모은_문자가_운영_원인으로_실패하면_묶음_모두_같은_원인이다() {
    assertFailedTogether(DeliveryOutcome.FAILED_OPERATIONAL, "OPERATIONAL");
  }

  @Test
  void 모은_문자가_확인되지_않은_운영_원인으로_실패하면_묶음_모두_같은_원인이다() {
    assertFailedTogether(DeliveryOutcome.FAILED_OPERATIONAL_SUSPECTED, "OPERATIONAL_SUSPECTED");
  }

  private void assertFailedTogether(DeliveryOutcome outcome, String cause) {
    sendAll();
    UUID a = enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    UUID b = enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    worker().runOnce();
    failByPoll(a, outcome, a, b);
    for (UUID id : List.of(a, b)) {
      assertThat(notice(id).get("status")).isEqualTo("FAILED");
      assertThat(notice(id).get("failure_cause")).isEqualTo(cause);
    }
  }

  private void sendAll() {
    doAnswer(call -> SmsSendResult.sent("m-" + call.<SmsMessage>getArgument(0).batchLeadId()))
        .when(gateway)
        .send(any());
  }

  /** 실제 전달 결과 조회로 그 묶음의 결과를 받는다(조회는 묶음 ID로 묻고 통지마다 적음). */
  private void failByPoll(UUID lead, DeliveryOutcome outcome, UUID... members) {
    fakeGateway.respondDelivery(lead, outcome);
    for (UUID id : members) {
      jdbc.update(
          "UPDATE state.notice SET next_poll_at = ? WHERE id = ?",
          Timestamp.from(Instant.now().minusSeconds(1)),
          id);
    }
    for (int i = 0;
        i < 5 && Arrays.stream(members).anyMatch(id -> "SENT".equals(notice(id).get("status")));
        i++) {
      poller.runOnce(500);
    }
  }

  /** 이 시험만 쓰는 수신 거부 조회(나머지는 실제 빈). */
  private SmsOptOuts optOutsOverride;

  @Test
  void 받을_회원의_번호가_수신_거부면_모으지_않고_줄마다_보내기_전_취소이며_한도와_기다림을_건드리지_않는다() {
    // #717 × #678: 수신 거부 검사가 모으기보다 앞이라 모인 줄도 묶음 없이 하나씩 취소된다
    UUID endRequest = request(room, "END_REQUEST");
    UUID closeConfirm = request(room, "CLOSE_CONFIRM");
    UUID first = enqueue(room, member, NoticeKind.REQUEST, endRequest);
    UUID second = enqueue(room, member, NoticeKind.REQUEST, closeConfirm);
    optOutsOverride = mock(SmsOptOuts.class);
    when(optOutsOverride.isOptedOut("01055556666")).thenReturn(true);
    long totalBefore = counted("sms-total");

    worker().runOnce();

    verify(gateway, never()).send(any());
    for (UUID id : List.of(first, second)) {
      assertThat(notice(id).get("status")).as(id.toString()).isEqualTo("CANCELLED");
      assertThat(notice(id).get("batch_lead_id")).isNull();
      assertThat(outboxStatus(id)).isEqualTo("CANCELLED");
    }
    assertThat(counted("sms-total")).isEqualTo(totalBefore);
    for (UUID request : List.of(endRequest, closeConfirm)) {
      // 기다림은 서비스 안 알림을 열람할 때부터 센다(#492). 취소로 시작하지 않는다
      assertThat(
              jdbc.queryForObject(
                  "SELECT first_notified_at FROM response_request WHERE id = ?",
                  java.sql.Timestamp.class,
                  request))
          .isNull();
    }
  }

  @Test
  void 모은_문자는_보낸_결과를_한_통으로_센다() {
    enqueue(room, member, NoticeKind.REQUEST, request(room, "END_REQUEST"));
    enqueue(room, member, NoticeKind.REQUEST, request(room, "CLOSE_CONFIRM"));
    enqueue(room, member, NoticeKind.RENOTIFY, request(room, "AMOUNT_CONFIRM"));
    var meters = new SimpleMeterRegistry();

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
            Duration.ofDays(36500),
            deliveryPollSchedule,
            sendGate,
            "fake",
            phone -> true,
            sendHold,
            null,
            meters)
        .runOnce();

    verify(gateway, times(1)).send(any());
    assertThat(meters.get(OutboxWorker.SEND_RESULT).tag("result", "sent").counter().count())
        .isEqualTo(1);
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
        optOutsOverride != null ? optOutsOverride : smsOptOuts,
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

  private Instant dueAt(UUID noticeId) {
    return jdbc.queryForObject(
            "SELECT next_attempt_at FROM outbox WHERE dedupe_key = ?",
            java.sql.Timestamp.class,
            "sms:" + noticeId)
        .toInstant();
  }

  private void due(UUID noticeId, Instant at) {
    jdbc.update(
        "UPDATE outbox SET next_attempt_at = ? WHERE dedupe_key = ?",
        java.sql.Timestamp.from(at),
        "sms:" + noticeId);
  }

  private Map<String, Object> notice(UUID id) {
    return jdbc.queryForMap("SELECT * FROM notice WHERE id = ?", id);
  }

  private String outboxStatus(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + noticeId);
  }
}
