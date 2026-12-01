package com.chilsuitjo.back.notification.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 회원 문자 링크 열기({@code POST /api/me/notices/{id}/open}, 06 NOTI-3c, #533)를 실제 API·DB로 본다. 받는 자리의 지금
 * 회원만 열고, 처음 열 때만 열람이 되어 기다림이 시작되며, 문자 설정은 바뀌지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MemberNoticeOpenApiTest {

  private static final String REGION = "9999999995";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private final Instant sentAt = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(600);
  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID landlordParty;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES (?, '테스트', '회원링크동') ON CONFLICT DO NOTHING",
        REGION);
    room = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at,"
            + " version) VALUES (?, ?, '회원 링크 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)",
        room,
        REGION);
    tenant = member();
    landlord = member();
    seat("TENANT", tenant);
    landlordParty = seat("LANDLORD", landlord);
  }

  /** 기본(꺼짐): 지금 화면은 응답 대상 하나만 보여 주므로, 모은 문자의 링크를 열어도 연 통지만 열람이다(보여 주지 않은 요청의 기다림을 열람으로 시작하지 않음). */
  @Test
  void 기본으로는_모은_문자의_링크를_열어도_연_통지만_열람이다() throws Exception {
    UUID leadRequest = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(leadRequest, landlordParty, "SENT", null);
    UUID otherRequest = request("WAITING", "CLOSE_CONFIRM");
    UUID other = smsNotice(otherRequest, landlordParty, "SENT", null);
    jdbc.update("UPDATE state.notice SET batch_lead_id = ? WHERE id = ?", lead, other);

    open(lead, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.target.kind").value("ROOM_RECORD"));

    assertThat(notice(lead).get("status")).isEqualTo("VIEWED");
    assertThat(notice(other).get("status")).isEqualTo("SENT");
    assertThat(waitStartedAt(otherRequest)).isNull();
  }

  /** 화면이 모은 요청들을 함께 보여 주게 된 뒤의 동작({@code app.notice.batch-open=true}). */
  @Nested
  @TestPropertySource(properties = "app.notice.batch-open=true")
  class BatchOpenOn {

    /** NOTI-1: 모은 문자의 링크(이끈 통지)를 열면 그 문자에 담긴 같은 받는 자리의 보낸 통지가 모두 열람이다. 답은 요청마다 따로다. */
    @Test
    void 모은_문자의_링크를_열면_그_문자에_담긴_통지가_모두_열람이고_요청마다_기다림이_시작된다() throws Exception {
      UUID leadRequest = request("WAITING", "CORRECTION_CONFIRM");
      UUID lead = smsNotice(leadRequest, landlordParty, "SENT", null);
      UUID otherRequest = request("WAITING", "CLOSE_CONFIRM");
      UUID other = smsNotice(otherRequest, landlordParty, "DELIVERED", null);
      UUID answeredRequest = request("WAITING", "AMOUNT_CONFIRM");
      UUID answered = smsNotice(answeredRequest, landlordParty, "SENT", null);
      jdbc.update(
          "UPDATE state.response_request SET status = 'ANSWERED' WHERE id = ?", answeredRequest);
      UUID separate = smsNotice(request("WAITING", "END_REQUEST"), landlordParty, "SENT", null);
      // 같은 묶음 ID여도 다른 받는 자리의 통지는 이 회원의 열람이 아니다(만들어지지 않지만 막아 둔다)
      UUID tenantParty =
          jdbc.queryForObject(
              "SELECT id FROM state.party WHERE room_record_id = ? AND side = 'TENANT'",
              UUID.class,
              room);
      UUID otherSeat = smsNotice(request("WAITING", "PROPOSAL"), tenantParty, "SENT", null);
      jdbc.update(
          "UPDATE state.notice SET batch_lead_id = ? WHERE id IN (?, ?, ?)",
          lead,
          other,
          answered,
          otherSeat);

      open(lead, landlord)
          .andExpect(status().isOk())
          // 응답은 지금처럼 이끈 통지의 요청 대상(06 4-1 모양 변경은 A 확인 뒤)
          .andExpect(jsonPath("$.target.kind").value("ROOM_RECORD"));

      assertThat(notice(lead).get("status")).isEqualTo("VIEWED");
      assertThat(notice(other).get("status")).isEqualTo("VIEWED");
      assertThat(waitStartedAt(otherRequest)).isNotNull();
      // 닫힌 요청의 통지는 열람으로 바꾸지 않는다(기다림이 이미 끝남). 다른 문자의 통지는 그대로
      assertThat(notice(answered).get("status")).isEqualTo("SENT");
      assertThat(notice(separate).get("status")).isEqualTo("SENT");
      assertThat(notice(otherSeat).get("status")).isEqualTo("SENT");
    }
  }

  @Test
  void 모은_문자의_다른_통지_ID로_열면_그_통지만_열람이다() throws Exception {
    UUID lead = smsNotice(request("WAITING", "CORRECTION_CONFIRM"), landlordParty, "SENT", null);
    UUID other = smsNotice(request("WAITING", "CLOSE_CONFIRM"), landlordParty, "SENT", null);
    jdbc.update("UPDATE state.notice SET batch_lead_id = ? WHERE id = ?", lead, other);

    open(other, landlord).andExpect(status().isOk());

    assertThat(notice(other).get("status")).isEqualTo("VIEWED");
    assertThat(notice(lead).get("status")).isEqualTo("SENT");
  }

  @Test
  void 받는_회원이_처음_열면_열어_봤어요가_되고_기다림이_시작되며_다시_열어도_같다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);

    open(notice, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.target.kind").value("ROOM_RECORD"))
        .andExpect(jsonPath("$.target.id").value(room.toString()));

    Map<String, Object> first = notice(notice);
    assertThat(first.get("status")).isEqualTo("VIEWED");
    assertThat(first.get("viewed_at")).isNotNull();
    Timestamp started = waitStartedAt(request);
    assertThat(started).isNotNull();

    // 다시 열면 시각·응답이 그대로다
    open(notice, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()));
    assertThat(notice(notice).get("viewed_at")).isEqualTo(first.get("viewed_at"));
    assertThat(waitStartedAt(request)).isEqualTo(started);
    // 여는 것으로 문자 설정을 바꾸지 않는다(NOTI-8b)
    assertThat(
            jdbc.queryForObject(
                "SELECT sms_enabled FROM state.member WHERE id = ?", Boolean.class, landlord))
        .isTrue();
  }

  @Test
  void 받는_사람이_아니거나_없는_통지거나_회원_문자가_아니면_NOT_FOUND이고_아무것도_바꾸지_않는다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);

    open(notice, tenant).andExpect(status().isNotFound());
    open(notice, member()).andExpect(status().isNotFound());
    open(UUID.randomUUID(), landlord).andExpect(status().isNotFound());
    assertThat(notice(notice).get("status")).isEqualTo("SENT");

    // 서비스 안 알림 통지, 보내기 전 취소한 문자
    UUID inApp = inAppNotice(request, landlordParty);
    open(inApp, landlord).andExpect(status().isNotFound());
    UUID cancelled = smsNotice(request, landlordParty, "CANCELLED", null);
    open(cancelled, landlord).andExpect(status().isNotFound());
    assertThat(waitStartedAt(request)).isNull();
  }

  @Test
  void 받는_자리를_떠났으면_NOT_FOUND다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);
    jdbc.update(
        "UPDATE state.party SET status = 'EMPTY', member_id = NULL, connected_at = NULL WHERE id = ?",
        landlordParty);

    open(notice, landlord).andExpect(status().isNotFound());
  }

  @Test
  void 답한_요청이면_열람을_적지_않고_상세를_알려_준다() throws Exception {
    UUID request = request("ANSWERED");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);

    open(notice, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()));

    assertThat(notice(notice).get("status")).isEqualTo("SENT");
    assertThat(notice(notice).get("viewed_at")).isNull();
  }

  @Test
  void 최종_실패한_문자는_늦게_열어도_열람으로_바꾸지_않는다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "FAILED", null);

    open(notice, landlord).andExpect(status().isOk());

    assertThat(notice(notice).get("status")).isEqualTo("FAILED");
    assertThat(waitStartedAt(request)).isNull();
  }

  @Test
  void 재통지_문자를_열면_미확인_기한을_적는다() throws Exception {
    UUID request = request("WAITING");
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = ?, renotify_due_at = ? WHERE id = ?",
        Timestamp.from(sentAt.minusSeconds(3 * 86400)),
        Timestamp.from(sentAt.minusSeconds(60)),
        request);
    UUID renotice = smsNotice(request, landlordParty, "SENT", null);
    jdbc.update("UPDATE state.notice SET kind = 'RENOTIFY' WHERE id = ?", renotice);

    open(renotice, landlord).andExpect(status().isOk());

    assertThat(notice(renotice).get("status")).isEqualTo("VIEWED");
    assertThat(
            jdbc.queryForObject(
                "SELECT unconfirmed_due_at FROM state.response_request WHERE id = ?",
                Timestamp.class,
                request))
        .isNotNull();
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    UUID notice = smsNotice(request("WAITING"), landlordParty, "SENT", null);

    mvc.perform(post("/api/me/notices/{id}/open", notice)).andExpect(status().isUnauthorized());
    assertThat(notice(notice).get("status")).isEqualTo("SENT");
  }

  // ---- 준비물 ----

  private ResultActions open(UUID notice, UUID who) throws Exception {
    return mvc.perform(post("/api/me/notices/{id}/open", notice).with(loginAs(who)));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', true, CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID seat(String side, UUID memberId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId);
    return id;
  }

  private UUID request(String status) {
    return request(status, "CORRECTION_CONFIRM");
  }

  /** 대상 없는 종류의 요청. 같은 종류의 기다림은 호실마다 하나다(ux_response_request_waiting). */
  private UUID request(String status, String kind) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.response_request (id, room_record_id, kind, requested_by_side, status,
          created_at, version)
        VALUES (?, ?, ?, 'TENANT', ?, ?, 0)
        """,
        id,
        room,
        kind,
        status,
        Timestamp.from(sentAt.minusSeconds(60)));
    return id;
  }

  private UUID smsNotice(UUID request, UUID party, String status, UUID linkId) {
    UUID id = UUID.randomUUID();
    boolean sent = !status.equals("CANCELLED") && !status.equals("REQUESTED");
    jdbc.update(
        """
        INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,
          kind, channel, status, link_id, sent_at, failed_at, provider_message_id,
          batch_lead_id, delivery_check_due_at, created_at, version)
        VALUES (?, ?, ?, ?, 'REQUEST', 'SMS', ?, ?, ?, ?, ?, ?, ?, ?, 0)
        """,
        id,
        room,
        request,
        party,
        status,
        linkId,
        sent ? Timestamp.from(sentAt) : null,
        status.equals("FAILED") ? Timestamp.from(sentAt.plusSeconds(60)) : null,
        sent ? "fake-" + id : null,
        sent ? id : null,
        sent && !status.equals("FAILED") ? Timestamp.from(sentAt.plusSeconds(3 * 86400)) : null,
        Timestamp.from(sentAt.minusSeconds(1)));
    return id;
  }

  private UUID inAppNotice(UUID request, UUID party) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,
          kind, channel, status, created_at, version)
        VALUES (?, ?, ?, ?, 'REQUEST', 'IN_APP', 'REQUESTED', ?, 0)
        """,
        id,
        room,
        request,
        party,
        Timestamp.from(sentAt));
    return id;
  }

  private Map<String, Object> notice(UUID id) {
    return jdbc.queryForMap("SELECT status, viewed_at FROM state.notice WHERE id = ?", id);
  }

  private Timestamp waitStartedAt(UUID request) {
    return jdbc.queryForObject(
        "SELECT first_notified_at FROM state.response_request WHERE id = ?",
        Timestamp.class,
        request);
  }
}
