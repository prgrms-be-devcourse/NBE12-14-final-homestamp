package com.chilsuitjo.back.room.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 공유 그만두기·다시 공유하기 저장 경로(06 CONS-3, #314 A, #370 ①②③)를 실제 DB 응답 요청({@code JpaWaitService})으로 띄운다.
 * HTTP 입구는 아직 없어 {@link SharingService}를 직접 부르고, 결과는 수리 건 상세 API로 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SharingStopFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SharingService sharing;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = insertRoom();
    tenant = member();
    landlord = member();
    part = part();
  }

  @Test
  void 그만두면_자리와_닫힌_요청이_행동과_같은_시각이고_두_사람의_상세에서_공유_중단으로_닫혀_보인다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    act(caseId, tenant, "start").andExpect(status().isOk());
    act(caseId, tenant, "request-close").andExpect(status().isOk());

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    // ① 자리·요청 닫힘·행동 기록이 같은 requestContext.at()
    Timestamp actionAt = actionAt("STOP_SHARING");
    Map<String, Object> seat = seat(PartySide.LANDLORD);
    assertThat(seat).containsEntry("status", "SHARING_STOPPED");
    assertThat(seat.get("sharing_stopped_at")).isEqualTo(actionAt);
    assertThat(requests(caseId))
        .extracting(
            row -> row.get("kind"), row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("DEFECT_CONFIRM", "CLOSED", "SHARING_STOPPED"),
            org.assertj.core.groups.Tuple.tuple("CLOSE_CONFIRM", "CLOSED", "SHARING_STOPPED"));
    assertThat(requests(caseId))
        .allSatisfy(row -> assertThat(row.get("closed_at")).isEqualTo(actionAt));

    // ③ 그만둔 사람과 남은 사람 모두 종료 확인이 CLOSED·SHARING_STOPPED이고 closedAt == asOf(#383)
    String at = actionAt.toInstant().toString();
    for (UUID viewer : List.of(landlord, tenant)) {
      detail(caseId, viewer)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.asOf").value(at))
          .andExpect(jsonPath("$.closeRequest.status").value("CLOSED"))
          .andExpect(jsonPath("$.closeRequest.closedReason").value("SHARING_STOPPED"))
          .andExpect(jsonPath("$.closeRequest.closedAt").value(at));
    }
  }

  @Test
  void 기다리던_거주_종료_요청은_공유를_그만둬도_닫히지_않는다() throws Exception {
    // 03 B·CONS-3n: 유효한 거주 종료 요청은 유지
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    mvc.perform(
            post("/api/rooms/{id}/move-out", room)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "move-" + UUID.randomUUID()))
        .andExpect(status().isOk());

    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.response_request WHERE room_record_id = ? AND kind = 'END_REQUEST'",
                String.class,
                room))
        .isEqualTo("WAITING");
  }

  @Test
  void 상대가_아직_초대됨이면_보낸_초대_링크가_공유_중단으로_닫힌다() {
    connected(PartySide.TENANT, tenant);
    UUID invitedSeat = invited(PartySide.LANDLORD);
    UUID link = inviteLink(invitedSeat, tenant);

    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT invalidated_reason, invalidated_at FROM state.link WHERE id = ?", link);
    assertThat(row).containsEntry("invalidated_reason", "SHARING_STOPPED");
    assertThat(row.get("invalidated_at")).isEqualTo(actionAt("STOP_SHARING"));
    assertThat(seat(PartySide.LANDLORD)).containsEntry("status", "INVITED");
  }

  @Test
  void 이미_그만둔_사람은_다시_그만둘_수_없다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThatThrownBy(() -> sharing.stop(room, tenant, "stop-" + UUID.randomUUID()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.SHARING_STOPPED));
  }

  @Test
  void 상대가_탈퇴해_제한이_풀린_공유_중단은_다시_그만두지_않는다() {
    // CONS-3p: pipeline은 막지 않지만 내 자리가 연결됨이 아니라 규칙이 막는다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    assertThatThrownBy(() -> sharing.stop(room, tenant, "stop-" + UUID.randomUUID()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
  }

  @Test
  void 같은_키로_다시_부르면_처음_결과이고_행동이_하나만_남는다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    String key = "stop-" + UUID.randomUUID();

    sharing.stop(room, tenant, key);
    assertThat(sharing.stop(room, tenant, key).replayed()).isTrue();

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'STOP_SHARING'",
                Integer.class,
                room))
        .isEqualTo(1);
  }

  @Test
  void 기다리는_고친_내용은_공유_중단으로_닫히고_미확인은_남는다() {
    // 03 G, #370 Q4: 고친 내용 확인 요청은 기다림만 닫으므로 고친 내용 행도 같은 범위
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID waiting = correction("WAITING");
    UUID unconfirmed = correction("UNCONFIRMED");

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    Map<String, Object> closed =
        jdbc.queryForMap(
            "SELECT status, closed_reason, closed_at FROM state.correction_request WHERE id = ?",
            waiting);
    assertThat(closed)
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "SHARING_STOPPED");
    assertThat(closed.get("closed_at")).isEqualTo(actionAt("STOP_SHARING"));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.correction_request WHERE id = ?",
                String.class,
                unconfirmed))
        .isEqualTo("UNCONFIRMED");
  }

  // ---- 다시 공유하기 ----

  @Test
  void 다시_공유하면_연결됨이고_그만둔_시각이_비며_동의가_같이_남고_닫힌_것은_되살리지_않는다() {
    // CONS-3c, 06 4장 ⑤ "RESUME_SHARING, SHARE_CONSENT, 내 자리 연결됨 (S 비움)"
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID waiting = correction("WAITING");
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent);

    assertThat(seat(PartySide.TENANT))
        .containsEntry("status", "CONNECTED")
        .containsEntry("sharing_stopped_at", null);
    assertThat(
            jdbc.queryForObject(
                "SELECT payload->>'consentVersion' FROM record.action"
                    + " WHERE room_record_id = ? AND type = 'SHARE_CONSENT'",
                String.class,
                room))
        .isEqualTo(shareConsent);
    assertThat(actionAt("SHARE_CONSENT")).isEqualTo(actionAt("RESUME_SHARING"));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.correction_request WHERE id = ?", String.class, waiting))
        .isEqualTo("CLOSED");
  }

  @Test
  void 상대만_그만뒀으면_연결된_내가_다시_공유할_수_없다() {
    // CONS-3d
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThat(seat(PartySide.LANDLORD)).containsEntry("status", "SHARING_STOPPED");
  }

  @Test
  void 상대가_탈퇴했으면_다시_공유할_수_없고_동의도_남지_않는다() {
    // CONS-3p: 함께 볼 상대가 없다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThat(seat(PartySide.TENANT)).containsEntry("status", "SHARING_STOPPED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'SHARE_CONSENT'",
                Integer.class,
                room))
        .isZero();
  }

  @Test
  void 둘_다_그만뒀으면_한쪽만_다시_공유하고_상대는_공유_중단으로_남는다() {
    // CONS-3f
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent);

    assertThat(seat(PartySide.TENANT)).containsEntry("status", "CONNECTED");
    Map<String, Object> other = seat(PartySide.LANDLORD);
    assertThat(other).containsEntry("status", "SHARING_STOPPED");
    assertThat(other.get("sharing_stopped_at")).isNotNull();
  }

  @Test
  void 동의_판이_없으면_CONSENT_REQUIRED이고_지금_판이_아니면_VERSION_CONFLICT다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThatThrownBy(() -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), " "))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.CONSENT_REQUIRED));
    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), "old-version"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));
    assertThat(seat(PartySide.TENANT)).containsEntry("status", "SHARING_STOPPED");
  }

  @Test
  void 정산_완료_뒤에도_다시_공유한다() {
    // CONS-3i: 보기만 하지만 다시 공유 행동은 남는다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent);

    assertThat(seat(PartySide.TENANT)).containsEntry("status", "CONNECTED");
  }

  @Test
  void 다시_공유를_같은_키로_다시_부르면_처음_결과이고_행동이_하나만_남는다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    String key = "resume-" + UUID.randomUUID();

    sharing.resume(room, tenant, key, shareConsent);
    assertThat(sharing.resume(room, tenant, key, shareConsent).replayed()).isTrue();

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'RESUME_SHARING'",
                Integer.class,
                room))
        .isEqualTo(1);
  }

  // ---- 도우미 ----

  private UUID correction(String status) {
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

  private Timestamp actionAt(String type) {
    return jdbc.queryForObject(
        "SELECT created_at FROM record.action WHERE room_record_id = ? AND type = ?",
        Timestamp.class,
        room,
        type);
  }

  private Map<String, Object> seat(PartySide side) {
    return jdbc.queryForMap(
        "SELECT status, sharing_stopped_at FROM state.party WHERE room_record_id = ? AND side = ?",
        room,
        side.name());
  }

  private List<Map<String, Object>> requests(UUID caseId) {
    return jdbc.queryForList(
        "SELECT kind, status, closed_reason, closed_at FROM state.response_request"
            + " WHERE repair_case_id = ?",
        caseId);
  }

  private ResultActions detail(UUID caseId, UUID memberId) throws Exception {
    return mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(memberId)));
  }

  private UUID register() throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
                            + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                            + "\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions act(UUID caseId, UUID memberId, String action) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/" + action, caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", action + "-" + UUID.randomUUID()));
  }

  private UUID insertRoom() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void connected(PartySide side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side.name(),
        memberId);
  }

  private UUID invited(PartySide side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, status, invite_phone, invite_id, created_at, version)
        VALUES (?, ?, ?, 'INVITED', '01012345678', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side.name(),
        UUID.randomUUID());
    return id;
  }

  private UUID inviteLink(UUID partyId, UUID issuedBy) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.link
          (id, room_record_id, kind, party_id, token_hash, issued_by_member_id, created_at, version)
        VALUES (?, ?, 'INVITE', ?, ?, ?, ?, 0)
        """,
        id,
        room,
        partyId,
        "hash-" + id,
        issuedBy,
        Timestamp.from(Instant.now()));
    return id;
  }

  private UUID part() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        id,
        room);
    return id;
  }
}
