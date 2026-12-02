package com.chilsuitjo.back.inspection.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.ErrorCode;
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

/**
 * 06 4-7 {@code POST /api/inspections/{id}/finish}(퇴거 점검 마침, INSP-3, 03 A "퇴거 점검 마침"). 기준 측의 {@code
 * FINISH_INSPECTION} 뒤에 세입자 측이면 거주 종료({@code MOVE_OUT}), 집주인 측이면 거주 종료 요청({@code REQUEST_END})이 같은
 * 요청으로 남는다. 상세의 {@code finish} 버튼은 호실 상세의 {@code move-out}과 같은 활성화 설정을 따르므로 켠 채로 본다. 꺼진 기본값은 {@link
 * InspectionFinishDisabledApiTest}가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.room.end.actions-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspectionFinishApiTest {

  /** 시·도 이름이 "종료시"라 앞 두 자리를 따로 쓴다. 앞 두 자리가 같은 테스트 지역은 시·도 이름이 같아야 한다(RegionApiTest). */
  static final String REGION = "9699999904";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private UUID tenant;
  private UUID landlord;

  @BeforeEach
  void setUp() {
    region(jdbc);
    tenant = member(jdbc);
    landlord = member(jdbc);
  }

  // ---- 세입자 측 ----

  @Test
  void INSP_3_세입자가_퇴거_점검을_마치면_바로_거주_종료이고_점검은_잠기지_않는다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);

    finish(inspection, tenant, key())
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist("Idempotent-Replayed"))
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.status").value("ENDED"))
        .andExpect(jsonPath("$.endRequested").value(false));

    assertThat(roomStatus(room)).isEqualTo("ENDED");
    List<Map<String, Object>> actions = actions(room);
    assertThat(actions)
        .extracting(a -> a.get("type"))
        .containsExactly("START_INSPECTION", "OPEN_SETTLEMENT", "FINISH_INSPECTION", "MOVE_OUT");
    assertThat(actions.get(2).get("inspection_id")).isEqualTo(inspection);
    assertThat(actions.get(2).get("actor_side")).isEqualTo("TENANT");
    // 마침과 거주 종료는 한 요청이다
    assertThat(actions.get(2).get("request_id")).isEqualTo(actions.get(3).get("request_id"));
    // 점검은 거주 종료와 따로 잠긴다(03 H)
    assertThat(inspectionStatus(inspection)).isEqualTo("DRAFT");
    // 퇴거 점검 마침도 같은 거주 종료 저장을 지나 양쪽에 거주 종료 안내가 남는다(#821)
    assertThat(
            jdbc.queryForList(
                "SELECT member_id FROM state.in_app_notification"
                    + " WHERE room_record_id = ? AND topic = 'RESIDENCE_ENDED'",
                UUID.class,
                room))
        .containsExactlyInAnyOrder(tenant, landlord);
  }

  @Test
  void INSP_3a_거주_종료_뒤에도_상대는_잠기지_않은_퇴거_점검에_항목을_더할_수_있다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);
    finish(inspection, tenant, key()).andExpect(status().isOk());

    detail(inspection, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.availableActions", hasItem("items")));
  }

  // ---- 집주인 측 ----

  @Test
  void INSP_3_집주인이_퇴거_점검을_마치면_거주_종료_요청이_가고_거주_중이다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, landlord);

    finish(inspection, landlord, key())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LIVING"))
        .andExpect(jsonPath("$.endRequested").value(true));

    assertThat(roomStatus(room)).isEqualTo("LIVING");
    assertThat(actions(room))
        .extracting(a -> a.get("type"))
        .endsWith("FINISH_INSPECTION", "REQUEST_END");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.response_request WHERE room_record_id = ?"
                    + " AND kind = 'END_REQUEST'",
                String.class,
                room))
        .isEqualTo("WAITING");
  }

  @Test
  void 물을_세입자가_없는_집주인이_마치면_바로_거주_종료다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    seat(jdbc, room, "TENANT", null, "EMPTY");
    UUID inspection = startMoveOut(mvc, room, landlord);

    finish(inspection, landlord, key())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ENDED"))
        .andExpect(jsonPath("$.endRequested").value(false));

    Map<String, Object> last = actions(room).getLast();
    assertThat(last.get("type")).isEqualTo("MOVE_OUT");
    assertThat(last.get("solo_reason")).isEqualTo("NO_COUNTERPART");
  }

  @Test
  void 이미_거주_종료_요청을_보낸_집주인이_다시_마치면_INVALID_STATE이고_마침도_남지_않는다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, landlord);
    finish(inspection, landlord, key()).andExpect(status().isOk());

    finish(inspection, landlord, key())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    assertThat(countActions(room, "FINISH_INSPECTION")).isEqualTo(1);
  }

  // ---- 막히는 경우 ----

  @Test
  void 기준_측이_아니면_INVALID_STATE이고_아무것도_남지_않는다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);

    finish(inspection, landlord, key())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    assertThat(countActions(room, "FINISH_INSPECTION")).isZero();
    assertThat(countActions(room, "REQUEST_END")).isZero();
    assertThat(roomStatus(room)).isEqualTo("LIVING");
  }

  @Test
  void 입주_점검은_마칠_수_없다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    UUID inspection = start(mvc, room, tenant, "MOVE_IN");

    finish(inspection, tenant, key())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    assertThat(roomStatus(room)).isEqualTo("LIVING");
  }

  @Test
  void 거주_종료_뒤에는_마칠_수_없다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);
    finish(inspection, tenant, key()).andExpect(status().isOk());

    finish(inspection, tenant, key())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    assertThat(countActions(room, "FINISH_INSPECTION")).isEqualTo(1);
  }

  @Test
  void 공유를_그만둔_작성자는_마칠_수_없다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        room);

    finish(inspection, tenant, key())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.SHARING_STOPPED.name()));

    assertThat(roomStatus(room)).isEqualTo("LIVING");
  }

  @Test
  void 남의_점검이면_NOT_FOUND다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);

    finish(inspection, member(jdbc), key()).andExpect(status().isNotFound());
  }

  @Test
  void 같은_키로_다시_오면_처음_결과를_돌려준다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);
    String key = key();
    finish(inspection, tenant, key).andExpect(status().isOk());

    finish(inspection, tenant, key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.status").value("ENDED"));

    assertThat(countActions(room, "FINISH_INSPECTION")).isEqualTo(1);
    assertThat(countActions(room, "MOVE_OUT")).isEqualTo(1);
  }

  // ---- 상세 버튼 ----

  @Test
  void 상세의_finish는_거주_중_기준_측에게만_있다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, tenant);

    detail(inspection, tenant).andExpect(jsonPath("$.availableActions", hasItem("finish")));
    finish(inspection, tenant, key()).andExpect(status().isOk());
    detail(inspection, tenant).andExpect(jsonPath("$.availableActions", not(hasItem("finish"))));
  }

  @Test
  void 입주_점검_상세에는_finish가_없다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    UUID inspection = start(mvc, room, tenant, "MOVE_IN");

    detail(inspection, tenant).andExpect(jsonPath("$.availableActions", not(hasItem("finish"))));
  }

  @Test
  void 거주_종료_요청을_보낸_집주인_상세에는_finish가_없다() throws Exception {
    UUID room = room(jdbc);
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    UUID inspection = startMoveOut(mvc, room, landlord);
    finish(inspection, landlord, key()).andExpect(status().isOk());

    detail(inspection, landlord).andExpect(jsonPath("$.availableActions", not(hasItem("finish"))));
  }

  // ---- 도우미 ----

  private ResultActions finish(UUID inspection, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/inspections/{id}/finish", inspection)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key));
  }

  private ResultActions detail(UUID inspection, UUID memberId) throws Exception {
    return mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(memberId)));
  }

  static UUID startMoveOut(MockMvc mvc, UUID room, UUID memberId) throws Exception {
    return start(mvc, room, memberId, "MOVE_OUT");
  }

  static UUID start(MockMvc mvc, UUID room, UUID memberId, String kind) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(memberId))
                    .header("Idempotency-Key", key())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "MOVE_IN".equals(kind)
                            ? "{\"kind\":\"MOVE_IN\",\"moveInDate\":\"2026-01-01\"}"
                            : "{\"kind\":\"" + kind + "\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private List<Map<String, Object>> actions(UUID room) {
    return jdbc.queryForList(
        "SELECT type, actor_side, inspection_id, request_id, payload->>'solo_reason' AS solo_reason"
            + " FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
        room);
  }

  private int countActions(UUID room, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = ?",
        Integer.class,
        room,
        type);
  }

  private String roomStatus(UUID room) {
    return jdbc.queryForObject(
        "SELECT status FROM state.room_record WHERE id = ?", String.class, room);
  }

  private String inspectionStatus(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT status FROM state.inspection WHERE id = ?", String.class, inspection);
  }

  static void region(JdbcTemplate jdbc) {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '종료시', '종료구', '점검동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
  }

  static UUID room(JdbcTemplate jdbc) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at,"
            + " version) VALUES (?, ?, '302호', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)",
        id,
        REGION);
    return id;
  }

  static UUID seat(JdbcTemplate jdbc, UUID room, String side, UUID memberId, String seatStatus) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, invite_phone, status, connected_at,
           sharing_stopped_at, created_at, version)
        VALUES (?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) IN ('NUMBER_ONLY', 'INVITED', 'REJECTED') THEN '01012345678' END,
          ?,
          CASE WHEN CAST(? AS varchar) IN ('CONNECTED', 'SHARING_STOPPED') THEN CURRENT_TIMESTAMP END,
          CASE WHEN CAST(? AS varchar) = 'SHARING_STOPPED' THEN CURRENT_TIMESTAMP END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        seatStatus,
        seatStatus,
        seatStatus,
        seatStatus);
    return id;
  }

  static UUID member(JdbcTemplate jdbc) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member (id, display_name, status, created_at, version)
        VALUES (?, '김하늘', 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
  }

  static String key() {
    return UUID.randomUUID().toString();
  }
}
