package com.chilsuitjo.back.settlement.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import com.chilsuitjo.back.settlement.repository.SettlementStateStore.AutocloseSkipped;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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
 * 06 KEEP-2a 정산 자동 마감(서버 행동 {@code AUTOCLOSE}, #537)을 pipeline·진짜 행동 기록 저장(PostgreSQL)까지 띄워 본다. 예약
 * 작업(D)이 하는 것처럼 {@code Actor.server()}로 {@link SettlementService#autocloseStep}을 넘긴다. 응답 요청은 가짜
 * 기다림({@code FakeWaitService})이 받는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettlementAutocloseTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;
  @Autowired private ActionPipeline pipeline;
  @Autowired private SettlementService service;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID settlement;
  private UUID otherTenant;

  @BeforeEach
  void setUp() throws Exception {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = room();
    tenant = member();
    landlord = member();
    seat(room, PartySide.TENANT, tenant);
    seat(room, PartySide.LANDLORD, landlord);
    settlement =
        created(
            mvc.perform(
                post("/api/rooms/{id}/settlement", room)
                    .with(loginAs(landlord))
                    .header("Idempotency-Key", "open")));
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
  }

  @Test
  void KEEP_2a_자동_마감하면_정산_완료와_삭제_예정일이_정해지고_남은_항목은_그대로다() throws Exception {
    UUID item = created(addItem(landlord, "item", 50_000));
    finish(tenant, "propose").andExpect(status().isOk());

    autoclose();

    Map<String, Object> roomRow =
        jdbc.queryForMap("SELECT * FROM state.room_record WHERE id = ?", room);
    assertThat(roomRow).containsEntry("status", "SETTLED");
    Instant settledAt = ((Timestamp) roomRow.get("settled_at")).toInstant();
    assertThat(((Timestamp) roomRow.get("delete_due_at")).toInstant())
        .isEqualTo(settledAt.plus(Duration.ofDays(365)));
    assertThat(
            jdbc.queryForMap(
                "SELECT actor_side, actor_key, settlement_id FROM record.action"
                    + " WHERE room_record_id = ? AND type = 'AUTOCLOSE'",
                room))
        .containsEntry("actor_side", null)
        .containsEntry("actor_key", "server")
        .containsEntry("settlement_id", settlement);
    // 열린 끝내기 요청은 정산 완료로 닫힌다(06 SET-5f). 확인 대기 항목은 미합의 그대로다
    assertThat(
            waits.statusOf(
                RequestTarget.of(TargetKind.SETTLEMENT, settlement),
                RequestKind.SETTLE_FINISH,
                PartySide.TENANT))
        .contains(RequestStatus.CLOSED);
    assertThat(itemStatus(item)).isEqualTo("PENDING");
  }

  @Test
  void KEEP_2a_자동_마감_뒤_끝내기_확인과_혼자_끝내기는_SETTLED다() throws Exception {
    finish(tenant, "propose").andExpect(status().isOk());
    int seen = snapshotNo();

    autoclose();

    confirm(landlord, "confirm", seen).andExpect(jsonPath("$.code").value("SETTLED"));
    alone(tenant, "alone").andExpect(jsonPath("$.code").value("SETTLED"));
    assertThat(actions("CONFIRM_FINISH")).isZero();
    assertThat(actions("FINISH_ALONE")).isZero();
  }

  @Test
  void KEEP_2a_공유를_그만둔_동안에도_자동_마감한다() {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        Timestamp.from(Instant.now()),
        room);

    autoclose();

    assertThat(roomStatus()).isEqualTo("SETTLED");
    assertThat(actions("AUTOCLOSE")).isOne();
  }

  @Test
  void 사람이_먼저_정산을_끝냈으면_자동_마감은_행동_없이_건너뛴다() throws Exception {
    finish(tenant, "propose").andExpect(status().isOk());
    confirm(landlord, "confirm", snapshotNo()).andExpect(jsonPath("$.settled").value(true));
    Object deleteDue =
        jdbc.queryForObject(
            "SELECT delete_due_at FROM state.room_record WHERE id = ?", Timestamp.class, room);

    assertThatThrownBy(this::autoclose).isInstanceOf(AutocloseSkipped.class);
    assertThat(actions("AUTOCLOSE")).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT delete_due_at FROM state.room_record WHERE id = ?", Timestamp.class, room))
        .isEqualTo(deleteDue);
  }

  @Test
  void 작업자가_같은_호실을_두_번_처리해도_행동은_한_번만_남는다() {
    autoclose();

    // 같은 키로 다시 돌아도, 다른 키로 돌아도 이미 정산 완료라 건너뛴다
    assertThatThrownBy(this::autoclose).isInstanceOf(AutocloseSkipped.class);
    assertThatThrownBy(() -> autoclose(room, "autoclose-again:" + room))
        .isInstanceOf(AutocloseSkipped.class);
    assertThat(actions("AUTOCLOSE")).isOne();
    assertThat(roomStatus()).isEqualTo("SETTLED");
  }

  @Test
  void KEEP_2a_정산을_연_적_없는_호실은_정산을_만들어_바로_완료하고_행동은_AUTOCLOSE_하나다() throws Exception {
    UUID other = endedRoomWithoutSettlement();

    autoclose(other);

    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM state.settlement WHERE room_record_id = ?", other);
    UUID created = (UUID) row.get("id");
    assertThat(row).containsEntry("deposit_status", "NOT_ENTERED").containsEntry("snapshot_no", 1);
    assertThat(roomStatus(other)).isEqualTo("SETTLED");
    assertThat(
            jdbc.queryForObject(
                "SELECT delete_due_at FROM state.room_record WHERE id = ?", Timestamp.class, other))
        .isNotNull();
    // 정산 열기는 남기지 않는다(#537 C 답 (가)). 자동 마감의 대상이 만든 정산이다
    assertThat(actions(other, "OPEN_SETTLEMENT")).isZero();
    assertThat(
            jdbc.queryForMap(
                "SELECT actor_side, actor_key, settlement_id FROM record.action"
                    + " WHERE room_record_id = ? AND type = 'AUTOCLOSE'",
                other))
        .containsEntry("actor_side", null)
        .containsEntry("actor_key", "server")
        .containsEntry("settlement_id", created);
    // 마감 뒤에도 정산 조회가 된다(NOT_FOUND가 아님)
    mvc.perform(get("/api/rooms/{id}/settlement", other).with(loginAs(otherTenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(created.toString()))
        .andExpect(jsonPath("$.depositStatus").value("NOT_ENTERED"));
  }

  @Test
  void 정산을_연_적_없는_호실도_두_번_돌면_두_번째는_건너뛰고_정산은_하나다() {
    UUID other = endedRoomWithoutSettlement();

    autoclose(other);

    assertThatThrownBy(() -> autoclose(other)).isInstanceOf(AutocloseSkipped.class);
    assertThatThrownBy(() -> autoclose(other, "autoclose-again:" + other))
        .isInstanceOf(AutocloseSkipped.class);
    assertThat(actions(other, "AUTOCLOSE")).isOne();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.settlement WHERE room_record_id = ?",
                Long.class,
                other))
        .isOne();
  }

  // ---- 도우미 ----

  /** 정산을 열지 않고 거주 종료된 호실(두 측 연결). */
  private UUID endedRoomWithoutSettlement() {
    UUID other = room();
    otherTenant = member();
    seat(other, PartySide.TENANT, otherTenant);
    seat(other, PartySide.LANDLORD, member());
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        other);
    return other;
  }

  /** 예약 작업(D)이 부르는 모양: 서버 주체, 호실마다 키 하나. */
  private void autoclose() {
    autoclose(room);
  }

  private void autoclose(UUID roomId) {
    autoclose(roomId, "autoclose:" + roomId);
  }

  private void autoclose(UUID roomId, String key) {
    pipeline.executeAll(ActionBatch.of(roomId, Actor.server(), key).step(service.autocloseStep()));
  }

  private ResultActions addItem(UUID member, String key, long amount) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/items", settlement)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"direction\":\"DEDUCT\",\"category\":\"벽지 손상\",\"amount\":"
                    + amount
                    + ",\"reason\":\"벽지 찢어짐\"}"));
  }

  private ResultActions finish(UUID member, String key) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/finish", settlement)
            .with(loginAs(member))
            .header("Idempotency-Key", key));
  }

  private ResultActions confirm(UUID member, String key, int seen) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/finish/confirm", settlement)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"seenVersionNo\":" + seen + "}"));
  }

  private ResultActions alone(UUID member, String key) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/finish/alone", settlement)
            .with(loginAs(member))
            .header("Idempotency-Key", key));
  }

  private String itemStatus(UUID item) {
    return jdbc.queryForObject(
        "SELECT status FROM state.settlement_item WHERE id = ?", String.class, item);
  }

  private int snapshotNo() {
    return jdbc.queryForObject(
        "SELECT snapshot_no FROM state.settlement WHERE id = ?", Integer.class, settlement);
  }

  private String roomStatus() {
    return roomStatus(room);
  }

  private String roomStatus(UUID roomId) {
    return jdbc.queryForObject(
        "SELECT status FROM state.room_record WHERE id = ?", String.class, roomId);
  }

  private long actions(String type) {
    return actions(room, type);
  }

  private long actions(UUID roomId, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = ?",
        Long.class,
        roomId,
        type);
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private UUID room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', ?, 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        Date.valueOf(LocalDate.parse("2026-03-01")));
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

  private void seat(UUID roomId, PartySide side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        roomId,
        side.name(),
        memberId);
  }
}
