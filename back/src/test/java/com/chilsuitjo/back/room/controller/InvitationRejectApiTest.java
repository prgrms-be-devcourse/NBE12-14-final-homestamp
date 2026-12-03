package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.correction.service.CorrectionCloser;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.WaitService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 초대 거절({@code POST /api/invitations/{partyId}/reject}, 06 ROOM-5b)의 저장이 같은 트랜잭션에서 하는 다섯 단계(#436,
 * #392 Q2, #478 (나))를 실제 DB로 본다: 초대한 측이 보낸 열린 요청 닫기 → 확인 전 고친 내용 닫기 → 그 자리 초대 링크 무효 → 그 링크의 보내지 않은
 * 문자 취소 → 자리 거절됨. 처음 초대는 실제 {@code invite} API로 해서 링크와 초대 문자가 실제로 쌓인다. 응답 요청은 실제 {@code
 * JpaWaitService}다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "test.notification.wait-service=jpa",
      // 보낼 줄 상태(PENDING·CANCELLED)를 보므로 작업자가 먼저 가져가지 않게 끈다
      "app.outbox.worker.enabled=false"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InvitationRejectApiTest {

  /** {@code InvitationApiTest}와 같은 법정동(시·도 97). */
  private static final String REGION = "9799999901";

  private static final Instant OPENED_AT = Instant.parse("2026-11-29T01:00:00.123456Z");

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private WaitService waits;
  @Autowired private ActionRequestContext requestContext;
  @Autowired private PlatformTransactionManager txManager;
  @MockitoSpyBean private CorrectionCloser corrections;

  private UUID me;
  private String invitePhone;
  private UUID invitee;
  private final List<UUID> rooms = new ArrayList<>();

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '초대동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    me = member(phone());
    invitePhone = phone();
    invitee = member(invitePhone);
  }

  /** 이 테스트가 커밋한 문자를 치운다({@code CounterpartPhoneApiTest}와 같은 이유). */
  @AfterEach
  void cleanUp() {
    for (UUID r : rooms) {
      jdbc.update(
          """
          DELETE FROM state.outbox
          WHERE dedupe_key IN (SELECT 'sms:' || id FROM state.notice WHERE room_record_id = ?)
          """,
          r);
      jdbc.update("DELETE FROM state.notice WHERE room_record_id = ? AND status = 'CANCELLED'", r);
    }
  }

  @Test
  void 거절하면_초대한_측의_요청과_고친_내용이_닫히고_링크와_보내지_않은_문자가_닫힌다() throws Exception {
    Fixture f = invitedRoom();

    reject(f.seat()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));

    assertThat(statusOf("state.party", f.seat())).isEqualTo("REJECTED");
    // 1. 초대한 측(세입자)이 보낸 열린 요청은 종류와 상관없이 닫힌다. 반대 방향은 그대로
    assertThat(request(f.inspectionRequest()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "INVITE_REJECTED");
    assertThat(request(f.correctionRequest()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "INVITE_REJECTED");
    assertThat(request(f.oppositeRequest())).containsEntry("status", "WAITING");
    // 2. 확인 전 고친 내용(기다림·미확인)도 같은 이유로 닫힌다
    assertThat(correction(f.waitingCorrection()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "INVITE_REJECTED");
    assertThat(correction(f.unconfirmedCorrection()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "INVITE_REJECTED");
    // 3·4. 그 자리의 초대 링크는 거절 이유로 닫히고, 보내지 않은 초대 문자는 취소된다
    assertThat(linkReason(f.inviteLink())).isEqualTo("INVITE_REJECTED");
    assertThat(statusOf("state.notice", f.inviteNotice())).isEqualTo("CANCELLED");
    assertThat(outboxStatus(f.inviteNotice())).isEqualTo("CANCELLED");
    // 모두 거절 행동 하나의 시각이다
    Instant at = closedAt("state.response_request", f.inspectionRequest());
    assertThat(closedAt("state.response_request", f.correctionRequest())).isEqualTo(at);
    assertThat(closedAt("state.correction_request", f.waitingCorrection())).isEqualTo(at);
    assertThat(
            jdbc.queryForObject(
                    "SELECT invalidated_at FROM state.link WHERE id = ?",
                    Timestamp.class,
                    f.inviteLink())
                .toInstant())
        .isEqualTo(at);
    assertThat(actionTypes(f.room())).endsWith("REJECT_INVITE");
  }

  @Test
  void 거절된_자리의_초대_링크로는_열람도_연결도_안_된다() throws Exception {
    Fixture f = invitedRoom();
    String token = LinkToken.newToken();
    UUID tokenLink = inviteLink(f.room(), f.seat(), token);

    reject(f.seat()).andExpect(status().isOk());

    assertThat(linkReason(tokenLink)).isEqualTo("INVITE_REJECTED");
    mvc.perform(
            post("/api/public/links/view")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(ErrorCode.LINK_INVALID.name()));
    mvc.perform(
            post("/api/invitations/{id}/connect", f.seat())
                .with(loginAs(invitee))
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"consentVersion\":\""
                        + CURRENT
                        + "\",\"inviteId\":\""
                        + f.inviteId()
                        + "\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
  }

  @Test
  void 고친_내용을_닫은_뒤_실패하면_요청과_고친_내용_닫기와_자리가_함께_되돌아간다() throws Exception {
    // 링크 무효·문자 취소가 실패할 때 되돌아가는 것은 D InviteRejectSupportTest가 본다
    Fixture f = invitedRoom();
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              throw new IllegalStateException("고친 내용 닫은 뒤 실패");
            })
        .when(corrections)
        .closeAllInRoom(any(), any());

    reject(f.seat()).andExpect(status().isInternalServerError());

    assertThat(statusOf("state.party", f.seat())).isEqualTo("INVITED");
    assertThat(request(f.inspectionRequest())).containsEntry("status", "WAITING");
    assertThat(request(f.correctionRequest())).containsEntry("status", "WAITING");
    assertThat(correction(f.waitingCorrection())).containsEntry("status", "WAITING");
    assertThat(correction(f.unconfirmedCorrection())).containsEntry("status", "UNCONFIRMED");
    assertThat(linkReason(f.inviteLink())).isNull();
    assertThat(outboxStatus(f.inviteNotice())).isEqualTo("PENDING");
    assertThat(actionTypes(f.room())).doesNotContain("REJECT_INVITE");
  }

  @Test
  void 거절로_고친_내용이_닫히면_같은_칸을_다시_고칠_수_있다() throws Exception {
    // 다시 연결된 뒤에는 고친 쪽이 다시 요청한다(#478 B 리뷰). 기다리는 고친 내용이 남으면 칸마다 하나 제약에 막힌다
    Fixture f = invitedRoom();
    assertThatThrownBy(() -> correctionRow(f.room(), "WAITING"))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ux_correction_waiting");

    reject(f.seat()).andExpect(status().isOk());

    assertThatCode(() -> correctionRow(f.room(), "WAITING")).doesNotThrowAnyException();
  }

  /**
   * 세입자인 내가 만든 거주 중 호실의 집주인 자리를 실제 초대 API로 초대하고, 내가 보낸 열린 요청(점검 확인·고친 내용 확인)과 확인 전 고친 내용(기다림·미확인),
   * 반대 방향 요청 하나를 둔다.
   */
  private Fixture invitedRoom() throws Exception {
    UUID room = room();
    seat(room, "TENANT", me, "CONNECTED");
    UUID seat = seat(room, "LANDLORD", null, "EMPTY");
    mvc.perform(
            post("/api/rooms/{id}/invite", room)
                .with(loginAs(me))
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"phone\":\"" + invitePhone + "\",\"consentVersion\":\"" + CURRENT + "\"}"))
        .andExpect(status().isOk());
    UUID link =
        jdbc.queryForObject(
            "SELECT id FROM state.link WHERE room_record_id = ? AND kind = 'INVITE'",
            UUID.class,
            room);
    UUID notice =
        jdbc.queryForObject(
            "SELECT id FROM state.notice WHERE link_id = ? AND kind = 'INVITE'", UUID.class, link);
    UUID inviteId =
        jdbc.queryForObject("SELECT invite_id FROM state.party WHERE id = ?", UUID.class, seat);

    UUID inspectionRequest =
        open(
            room,
            RequestKind.INSPECTION_CONFIRM,
            RequestTarget.of(TargetKind.INSPECTION, inspection(room, "MOVE_IN")),
            PartySide.TENANT);
    UUID correctionRequest =
        open(
            room,
            RequestKind.CORRECTION_CONFIRM,
            RequestTarget.of(TargetKind.ROOM_RECORD, room),
            PartySide.TENANT);
    UUID oppositeRequest =
        open(
            room,
            RequestKind.INSPECTION_CONFIRM,
            RequestTarget.of(TargetKind.INSPECTION, inspection(room, "MOVE_OUT")),
            PartySide.LANDLORD);
    UUID waiting = correctionRow(room, "WAITING");
    UUID unconfirmed = correctionRow(room, "UNCONFIRMED");
    return new Fixture(
        room,
        seat,
        inviteId,
        link,
        notice,
        inspectionRequest,
        correctionRequest,
        oppositeRequest,
        waiting,
        unconfirmed);
  }

  private record Fixture(
      UUID room,
      UUID seat,
      UUID inviteId,
      UUID inviteLink,
      UUID inviteNotice,
      UUID inspectionRequest,
      UUID correctionRequest,
      UUID oppositeRequest,
      UUID waitingCorrection,
      UUID unconfirmedCorrection) {}

  private ResultActions reject(UUID seat) throws Exception {
    UUID inviteId =
        jdbc.queryForObject("SELECT invite_id FROM state.party WHERE id = ?", UUID.class, seat);
    return mvc.perform(
        post("/api/invitations/{id}/reject", seat)
            .with(loginAs(invitee))
            .header("Idempotency-Key", key())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"inviteId\":\"" + inviteId + "\"}"));
  }

  private UUID open(UUID room, RequestKind kind, RequestTarget target, PartySide side) {
    return new TransactionTemplate(txManager)
        .execute(status ->
            RequestContextTestSupport.within(
                requestContext,
                OPENED_AT,
                () -> waits.open(new OpenRequestCommand(room, kind, target, side))))
        .requestId();
  }

  /** 세입자가 남긴 입주일 고친 내용. 기다림은 칸마다 하나라 같은 칸에 두 번 넣으면 막힌다. */
  private UUID correctionRow(UUID room, String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.correction_request
          (id, room_record_id, field, new_value, target_key, requested_by_side, status,
           created_at, version)
        VALUES (?, ?, 'MOVE_IN_DATE', '"2026-11-01"'::jsonb, ?, 'TENANT', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        "MOVE_IN_DATE:" + room,
        status);
    return id;
  }

  /** 호실마다 종류별 점검은 하나라, 방향마다 다른 종류를 쓴다. */
  private UUID inspection(UUID room, String kind) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.inspection (id, room_record_id, kind, author_side, status, created_at, version)"
            + " VALUES (?, ?, ?, 'TENANT', 'DRAFT', CURRENT_TIMESTAMP, 0)",
        id,
        room,
        kind);
    return id;
  }

  private UUID inviteLink(UUID room, UUID party, String token) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.link (id, room_record_id, party_id, issued_by_member_id, kind, token_hash,"
            + " created_at, version) VALUES (?, ?, ?, ?, 'INVITE', ?, CURRENT_TIMESTAMP, 0)",
        id,
        room,
        party,
        me,
        LinkToken.hash(token));
    return id;
  }

  private Map<String, Object> request(UUID id) {
    return jdbc.queryForMap(
        "SELECT status, closed_reason FROM state.response_request WHERE id = ?", id);
  }

  private Map<String, Object> correction(UUID id) {
    return jdbc.queryForMap(
        "SELECT status, closed_reason FROM state.correction_request WHERE id = ?", id);
  }

  private Instant closedAt(String table, UUID id) {
    return jdbc.queryForObject(
            "SELECT closed_at FROM " + table + " WHERE id = ?", Timestamp.class, id)
        .toInstant();
  }

  private String linkReason(UUID link) {
    return jdbc.queryForObject(
        "SELECT invalidated_reason FROM state.link WHERE id = ?", String.class, link);
  }

  private String statusOf(String table, UUID id) {
    return jdbc.queryForObject("SELECT status FROM " + table + " WHERE id = ?", String.class, id);
  }

  private String outboxStatus(UUID notice) {
    return jdbc.queryForObject(
        "SELECT status FROM state.outbox WHERE dedupe_key = ?", String.class, "sms:" + notice);
  }

  private List<String> actionTypes(UUID room) {
    return jdbc.queryForList(
        "SELECT type FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
        String.class,
        room);
  }

  private UUID room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '302호', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION);
    rooms.add(id);
    return id;
  }

  private UUID seat(UUID room, String side, UUID memberId, String seatStatus) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        seatStatus,
        seatStatus);
    return id;
  }

  private UUID member(String verifiedPhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member (id, display_name, phone, phone_verified_at, status, created_at, version)
        VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        verifiedPhone);
    return id;
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String phone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
