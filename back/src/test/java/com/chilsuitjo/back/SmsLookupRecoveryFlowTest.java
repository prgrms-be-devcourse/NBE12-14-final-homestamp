package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsMessage;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.repository.MockSolapi;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.repository.SolapiClient;
import com.chilsuitjo.back.notification.repository.SolapiSettings;
import com.chilsuitjo.back.notification.repository.SolapiSmsGateway;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.service.DeliveryPollClaimer;
import com.chilsuitjo.back.notification.service.DeliveryResultPoller;
import com.chilsuitjo.back.notification.service.InMemoryRecipientDirectory;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.LinkAddresses;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.NoticeWaitStart;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.SendingRecovery;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * 업체가 접수한 문자의 메시지 ID를 우리가 잃은 경우(OPS-1 ④, #684·#686)를 보내기부터 전달·기다림 시작까지 이어서 본다. 실제 DB·작업자·멈춘 줄 복구·전달
 * 결과 조회기와 솔라피 구현({@link SolapiSmsGateway}, 묶음 찾기 켬)을 쓰고, 업체는 가짜 HTTP 서버({@link MockSolapi})다. 실제
 * 업체를 부르지 않는다.
 *
 * <ul>
 *   <li>응답 유실: 업체는 접수했는데 응답이 시간 제한을 넘어 결과 모름(메시지 ID 없음)
 *   <li>저장 실패: 업체 응답을 받은 뒤 결과를 적기 전에 멈춰 줄이 {@code SENDING}으로 남음 → 멈춘 줄 복구
 *   <li>찾기에서 같은 묶음 ID가 여럿이면 어느 것도 적지 않음
 * </ul>
 *
 * <p>어느 경우에도 업체 보내기 호출은 한 번이고, 찾은 ID가 실제로 접수된 그 메시지일 때만 전달·기다림 시작으로 이어진다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false"
    })
@ActiveProfiles("test")
class SmsLookupRecoveryFlowTest {

  private static final Duration RENOTIFY = Duration.ofHours(48);

  /** 솔라피 경로(SolapiClient의 값과 같음, 패키지 밖이라 글자로 적는다). */
  private static final String SEND_PATH = "/messages/v4/send-many/detail";

  private static final String LIST_PATH = "/messages/v4/list";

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
  @Autowired private NoticeWaitStart waitStart;

  private final MockSolapi solapi = new MockSolapi();
  private SolapiSmsGateway solapiGateway;
  private UUID room;
  private UUID party;

  @BeforeEach
  void setUp() {
    recipients.reset();
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES ('9999999995', '테스트', '찾기동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999995', '찾기 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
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
    // 응답 제한 1초: 응답 유실은 이보다 늦게 답하는 업체로 만든다
    SolapiSettings settings =
        new SolapiSettings(
            solapi.baseUrl(),
            "test-key",
            "test-secret",
            "0212345678",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1));
    solapiGateway =
        new SolapiSmsGateway(
            new SolapiClient(settings, Clock.systemUTC()),
            true,
            Duration.ofDays(1),
            new SimpleMeterRegistry());
  }

  @AfterEach
  void close() {
    solapi.close();
  }

  @Test
  void 업체가_접수한_뒤_응답을_잃어도_다시_보내지_않고_묶음_ID로_그_메시지를_찾아_전달과_기다림_시작으로_이어진다() {
    UUID request = waitingRequest();
    UUID notice = enqueue(request);
    // 업체는 접수했지만(메시지 ID 있음) 응답이 우리 응답 제한(1초)보다 늦다 → 결과 모름
    solapi.reply(SEND_PATH, new MockSolapi.Reply(200, accepted("M-lost"), Duration.ofMillis(2500)));

    worker(solapiGateway).runOnce();

    assertThat(sends()).isEqualTo(1);
    Map<String, Object> sent = notice(notice);
    assertThat(sent).containsEntry("status", "SENT").containsEntry("batch_lead_id", notice);
    assertThat(sent.get("provider_message_id")).isNull();
    assertThat(outboxStatus(notice)).isEqualTo("DONE");
    // 결과 모름은 전달 증거가 아니다: 기다림은 아직 시작되지 않는다
    assertThat(requestTime(request, "first_notified_at")).isNull();

    // 다시 돌려도 보내지 않는다(자동 다시 보내기 없음)
    worker(solapiGateway).runOnce();
    assertThat(sends()).isEqualTo(1);

    acceptedInProviderList("M-lost", notice);
    pollNow(notice);

    assertDeliveredAndWaitStarted(notice, request, "M-lost");
    assertThat(sends()).isEqualTo(1);
  }

  @Test
  void 업체_응답을_받은_뒤_결과를_적기_전에_멈춘_줄은_복구한_뒤_묶음_ID로_그_메시지를_찾아_전달과_기다림_시작으로_이어진다() {
    UUID request = waitingRequest();
    UUID notice = enqueue(request);
    solapi.reply(SEND_PATH, 200, accepted("M-unsaved"));

    // 작업자가 줄을 가져가 SENDING을 커밋하고(가져간 시각 11분 전) 업체를 부른 뒤, 결과를 적기 전에 앱이 멈춘 것과 같다.
    // 작업자 안에서 업체 호출 예외는 결과 모름으로 적히므로(멈춤이 아님), 가져가기·업체 호출을 작업자와 같은 값으로 따로 한다
    jdbc.update(
        "UPDATE outbox SET status = 'SENDING', attempts = 1, next_attempt_at = ? WHERE dedupe_key = ?",
        Timestamp.from(Instant.now().minus(Duration.ofMinutes(11))),
        "sms:" + notice);
    assertThat(solapiGateway.send(new SmsMessage(notice, "01012345678", "본문")).outcome())
        .isEqualTo(SmsSendResult.Outcome.SENT);

    assertThat(sends()).isEqualTo(1);
    assertThat(outboxStatus(notice)).isEqualTo("SENDING");
    assertThat(notice(notice)).containsEntry("status", "REQUESTED");

    // 멈춘 줄 복구(가져간 지 10분이 지난 SENDING): 다시 보내지 않고 결과 모름으로 맞춘다
    assertThat(recovery.runOnce(100)).isGreaterThanOrEqualTo(1);
    Map<String, Object> recovered = notice(notice);
    assertThat(recovered).containsEntry("status", "SENT").containsEntry("batch_lead_id", notice);
    assertThat(recovered.get("provider_message_id")).isNull();
    assertThat(outboxStatus(notice)).isEqualTo("DONE");
    worker(solapiGateway).runOnce();
    assertThat(sends()).isEqualTo(1);
    assertThat(requestTime(request, "first_notified_at")).isNull();

    acceptedInProviderList("M-unsaved", notice);
    pollNow(notice);

    assertDeliveredAndWaitStarted(notice, request, "M-unsaved");
    assertThat(sends()).isEqualTo(1);
  }

  @Test
  void 찾기에서_같은_묶음_ID가_여럿이면_어느_ID도_적지_않고_보낸_상태와_기다림_전으로_둔다() {
    UUID request = waitingRequest();
    UUID notice = enqueue(request);
    solapi.reply(SEND_PATH, new MockSolapi.Reply(200, accepted("M-one"), Duration.ofMillis(2500)));
    worker(solapiGateway).runOnce();
    assertThat(notice(notice).get("provider_message_id")).isNull();

    // 같은 묶음 ID가 두 통: 어느 쪽이 이 통지인지 모른다
    String page =
        "{\"limit\":500,\"messageList\":{"
            + listed("M-one", "4000", notice)
            + ","
            + listed("M-two", "4000", notice)
            + "}}";
    for (int i = 0; i < 10; i++) {
      solapi.reply(LIST_PATH, 200, page);
    }
    pollNow(notice);

    Map<String, Object> row = notice(notice);
    assertThat(row).containsEntry("status", "SENT");
    assertThat(row.get("provider_message_id")).isNull();
    assertThat(row.get("delivered_at")).isNull();
    assertThat(requestTime(request, "first_notified_at")).isNull();
    assertThat(sends()).isEqualTo(1);
  }

  private void assertDeliveredAndWaitStarted(UUID notice, UUID request, String messageId) {
    Map<String, Object> row = notice(notice);
    assertThat(row)
        .containsEntry("status", "DELIVERED")
        .containsEntry("provider_message_id", messageId);
    Instant delivered = ((Timestamp) row.get("delivered_at")).toInstant();
    // 기다림은 전달된 시각부터 센다(03 1-1 "타이머 시작점", 06 0-1 wait.renotify 48h)
    assertThat(requestTime(request, "first_notified_at")).isEqualTo(delivered);
    assertThat(requestTime(request, "renotify_due_at")).isEqualTo(delivered.plus(RENOTIFY));
    assertThat(requestTime(request, "unconfirmed_due_at")).isNull();
  }

  /**
   * 업체 목록에 그 메시지가 접수돼 있다. 묶음 찾기(날짜 범위)와 메시지 ID 결과 조회가 같은 목록 경로라, 같은 DB의 다른 시험 통지가 먼저 물어도 이 통지의 답이
   * 남도록 같은 쪽을 여러 번 둔다(다른 통지는 묶음 ID·메시지 ID가 달라 쓰지 않음).
   */
  private void acceptedInProviderList(String messageId, UUID batchLeadId) {
    String page =
        "{\"limit\":500,\"messageList\":{" + listed(messageId, "4000", batchLeadId) + "}}";
    for (int i = 0; i < 10; i++) {
      solapi.reply(LIST_PATH, 200, page);
    }
    solapi.listed(messageId, "4000", batchLeadId.toString());
  }

  private void pollNow(UUID notice) {
    jdbc.update(
        "UPDATE notice SET next_poll_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?",
        notice);
    new DeliveryResultPoller(
            new DeliveryPollClaimer(
                noticeRepository, Clock.systemUTC(), transactionManager, deliveryPollSchedule),
            noticeRepository,
            solapiGateway,
            Clock.systemUTC(),
            transactionManager,
            Duration.ofMinutes(2),
            waitStart,
            new SimpleMeterRegistry())
        .runOnce(500);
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

  private long sends() {
    return solapi.received().stream().filter(r -> r.path().equals(SEND_PATH)).count();
  }

  private UUID waitingRequest() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,
          created_at, version)
        VALUES (?, ?, 'CORRECTION_CONFIRM', 'TENANT', 'WAITING', CURRENT_TIMESTAMP, 0)
        """,
        id,
        room);
    return id;
  }

  private UUID enqueue(UUID request) {
    return transaction.execute(status ->
        noticeOutbox.enqueueSms(
            new SmsNoticeCommand(room, party, NoticeKind.REQUEST, request, null)));
  }

  private static String accepted(String messageId) {
    return """
    {"groupInfo":{"groupId":"G-flow","count":{"total":1,"registeredFailed":0}},
     "failedMessageList":[],
     "messageList":[{"messageId":"%s","statusCode":"2000","statusMessage":"정상 접수"}]}
    """
        .formatted(messageId);
  }

  private static String listed(String messageId, String status, UUID batchLeadId) {
    return ("\"%s\":{\"messageId\":\"%s\",\"statusCode\":\"%s\","
            + "\"dateCreated\":\"2026-12-07T00:00:00.000Z\","
            + "\"customFields\":{\"batchLeadId\":\"%s\"}}")
        .formatted(messageId, messageId, status, batchLeadId);
  }

  private Map<String, Object> notice(UUID id) {
    return jdbc.queryForMap("SELECT * FROM notice WHERE id = ?", id);
  }

  private String outboxStatus(UUID notice) {
    return jdbc.queryForObject(
        "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + notice);
  }

  private Instant requestTime(UUID request, String column) {
    Timestamp value =
        jdbc.queryForObject(
            "SELECT " + column + " FROM response_request WHERE id = ?", Timestamp.class, request);
    return value == null ? null : value.toInstant();
  }
}
