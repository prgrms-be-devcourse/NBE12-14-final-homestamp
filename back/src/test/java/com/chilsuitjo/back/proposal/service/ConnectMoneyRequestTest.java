package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.notification.service.ConnectionFollowUp;
import com.chilsuitjo.back.payment.dto.PayeeRequest;
import com.chilsuitjo.back.payment.dto.PayerRequest;
import com.chilsuitjo.back.payment.dto.PaymentCreateRequest;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결하면 연결 전에 남은 돈 기록의 확인 요청을 연다(#471, 06 LINK-1e 둘째 줄). 실제 지불 API와 연결 후속({@link
 * ConnectionFollowUp})으로 요청·통지·공개 시각을 보고, 연결한 회원이 확인 목록을 그리면({@code requests/shown}) 아직 나가지 않은 첫
 * 문자가 보내기 전 취소되는지 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "test.notification.wait-service=jpa",
      "app.outbox.worker.enabled=false",
      "notice.collect=2m"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ConnectMoneyRequestTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private PaymentService payments;
  @Autowired private RoomAccessService access;
  @Autowired private ConnectionFollowUp followUp;
  @Autowired private ActionRequestContext requestContext;

  private MoneyAgendaFixture f;
  private UUID landlordParty;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    landlordParty =
        jdbc.queryForObject(
            "SELECT id FROM state.party WHERE room_record_id = ? AND side = 'LANDLORD'",
            UUID.class,
            f.room);
    // 문자를 받는 회원(인증된 번호, 문자 켬)
    jdbc.update(
        "UPDATE state.member SET phone = ?, phone_verified_at = now() WHERE id = ?",
        "010" + String.format("%08d", (int) (Math.random() * 100_000_000)),
        f.landlord);
  }

  @Test
  void 연결하면_연결_전_지불의_금액_확인_요청을_열고_공개_시각을_채우며_첫_문자는_모으기_뒤로_미룬다() {
    disconnectLandlord();
    UUID payment = record(30_000);
    connectLandlord();
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    connect(at);

    Map<String, Object> request = request(payment);
    assertThat(request)
        .containsEntry("kind", "AMOUNT_CONFIRM")
        .containsEntry("status", "WAITING")
        .containsEntry("requested_by_side", "TENANT");
    assertThat(firstShownAt(payment)).isEqualTo(at);
    UUID sms = notice((UUID) request.get("id"), "SMS");
    assertThat(notice((UUID) request.get("id"), "IN_APP")).isNotNull();
    // 모으기 뒤에 나가고, 한 줄은 "곧 보낼게요"(scheduled_for는 만든 시각 그대로)
    Map<String, Object> row = outbox(sms);
    assertThat(row.get("status")).isEqualTo("PENDING");
    assertThat(((Timestamp) row.get("next_attempt_at")).toInstant()).isAfter(Instant.now());
  }

  @Test
  void 연결한_회원이_목록을_그리면_알림은_열람이고_아직_안_나간_첫_문자는_보내기_전_취소된다() throws Exception {
    disconnectLandlord();
    UUID payment = record(30_000);
    connectLandlord();
    connect(Instant.now().truncatedTo(ChronoUnit.MICROS));
    UUID requestId = (UUID) request(payment).get("id");
    UUID sms = notice(requestId, "SMS");
    UUID inApp = notice(requestId, "IN_APP");

    shown(requestId).andExpect(status().isOk()).andExpect(jsonPath("$.viewed").value(1));

    assertThat(noticeStatus(inApp)).isEqualTo("VIEWED");
    assertThat(noticeStatus(sms)).isEqualTo("CANCELLED");
    assertThat(outbox(sms).get("status")).isEqualTo("CANCELLED");
    assertThat(
            jdbc.queryForObject(
                "SELECT first_notified_at FROM state.response_request WHERE id = ?",
                Timestamp.class,
                requestId))
        .isNotNull();
  }

  @Test
  void 작업자가_이미_가져간_문자는_목록을_그려도_취소하지_않는다() throws Exception {
    disconnectLandlord();
    UUID payment = record(30_000);
    connectLandlord();
    connect(Instant.now().truncatedTo(ChronoUnit.MICROS));
    UUID requestId = (UUID) request(payment).get("id");
    UUID sms = notice(requestId, "SMS");
    jdbc.update("UPDATE state.outbox SET status = 'SENDING' WHERE dedupe_key = ?", "sms:" + sms);

    shown(requestId).andExpect(status().isOk());

    assertThat(noticeStatus(sms)).isEqualTo("REQUESTED");
    assertThat(outbox(sms).get("status")).isEqualTo("SENDING");
  }

  @Test
  void 초대한_쪽이_공유를_그만둔_동안이면_요청을_열지_않고_공개_시각도_채우지_않는다() {
    disconnectLandlord();
    UUID payment = record(30_000);
    connectLandlord();
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        f.room);

    connect(Instant.now().truncatedTo(ChronoUnit.MICROS));

    assertThat(
            jdbc.queryForList(
                "SELECT id FROM state.response_request WHERE payment_id = ?", payment))
        .isEmpty();
    assertThat(firstShownAt(payment)).isNull();
  }

  // ---- 준비물 ----

  private void connect(Instant at) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(tx ->
            RequestContextTestSupport.within(
                requestContext, at, () -> followUp.onConnected(f.room, landlordParty)));
  }

  private ResultActions shown(UUID requestId) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/requests/shown", f.room)
            .with(loginAs(f.landlord))
            .header("Idempotency-Key", "shown-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"requestIds\":[\"" + requestId + "\"]}"));
  }

  /** 세입자가 남긴 실제 지불 기록(MONEY-1). */
  private UUID record(long amount) {
    var recorder = access.require(f.room, f.tenant);
    return payments
        .record(
            recorder,
            "pay-" + Uuids.v7(),
            f.repair,
            new PaymentCreateRequest(
                new PayerRequest(PayerKind.TENANT, null),
                new PayeeRequest(PayeeKind.VENDOR, null),
                amount,
                LocalDate.of(2026, 11, 27),
                null,
                List.of(),
                true))
        .id();
  }

  private void disconnectLandlord() {
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        f.room);
  }

  private void connectLandlord() {
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', member_id = ?, connected_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        f.landlord,
        f.room);
  }

  private Map<String, Object> request(UUID payment) {
    return jdbc.queryForMap(
        "SELECT id, kind, status, requested_by_side FROM state.response_request"
            + " WHERE payment_id = ?",
        payment);
  }

  private UUID notice(UUID requestId, String channel) {
    return jdbc.queryForObject(
        "SELECT id FROM state.notice WHERE response_request_id = ? AND channel = ?"
            + " AND recipient_party_id = ?",
        UUID.class,
        requestId,
        channel,
        landlordParty);
  }

  private Map<String, Object> outbox(UUID noticeId) {
    return jdbc.queryForMap(
        "SELECT status, next_attempt_at FROM state.outbox WHERE dedupe_key = ?", "sms:" + noticeId);
  }

  private String noticeStatus(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT status FROM state.notice WHERE id = ?", String.class, noticeId);
  }

  private Instant firstShownAt(UUID payment) {
    Timestamp at =
        jdbc.queryForObject(
            "SELECT first_shown_at FROM state.payment WHERE id = ?", Timestamp.class, payment);
    return at == null ? null : at.toInstant();
  }
}
