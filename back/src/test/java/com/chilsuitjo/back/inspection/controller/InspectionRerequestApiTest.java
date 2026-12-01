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
import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Replay;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.inspection.rule.InspectionState;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import com.chilsuitjo.back.inspection.rule.InspectionTransitions;
import com.chilsuitjo.back.notification.rule.CloseAllScope;
import com.chilsuitjo.back.notification.service.WaitService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공유 중단으로 닫힌 점검 확인 요청을 다시 공유한 뒤 [확인 요청]으로 다시 보내기(#314 Q6, CONS-3 병합 조건 5, 03 6-6 8번). 실제 기다림({@code
 * JpaWaitService})과 DB로 본다. 공유 중단·다시 공유 API는 아직 없어서(CONS-3) 자리 행을 바꾸고, 공유 중단의 요청 닫기는 그 API가 부를
 * {@code closeAll(SHARING_STOPPED)}을 그대로 부른다. 세입자가 기준 측으로 점검을 쓴다. 아웃박스 작업자는 끈다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.outbox.worker.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspectionRerequestApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private WaitService waits;
  @Autowired private ActionReader actions;
  @Autowired private InspectionTransitions inspectionRules;
  @Autowired private TransactionTemplate transactions;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', DATE '2026-03-01', 'LIVING', 'TENANT',
                CURRENT_TIMESTAMP, 0)
        """,
        room);
    tenant = member();
    landlord = member();
    connectedSeat("TENANT", tenant);
    connectedSeat("LANDLORD", landlord);
    part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, (SELECT id FROM state.part_template ORDER BY sort_order LIMIT 1), '안방', '천장', 0,
               CURRENT_TIMESTAMP, 0
        """,
        part,
        room);
  }

  @Test
  void Q6_상대가_공유를_그만둬_닫힌_내_점검_확인은_다시_공유한_뒤_확인_요청으로_새로_연다() throws Exception {
    UUID inspection = requestedWith(1);
    assertThat(requests(inspection, "TENANT"))
        .extracting(r -> r.get("status"))
        .containsExactly("WAITING");

    stopSharingAndCloseRequests("LANDLORD");
    assertThat(requests(inspection, "TENANT"))
        .singleElement()
        .satisfies(r -> {
          assertThat(r).containsEntry("status", "CLOSED");
          assertThat(r).containsEntry("closed_reason", "SHARING_STOPPED");
        });
    // 상대가 그만둔 동안은 물을 수 없다(03 B, 불변식 18)
    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", not(hasItem("request-confirm"))));
    requestConfirm(tenant, inspection, "while-stopped")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));

    resumeSharing("LANDLORD");
    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", hasItem("request-confirm")));
    requestConfirm(tenant, inspection, "rerequest")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REQUESTED"));

    // 닫힌 요청은 되살리지 않고 새 요청 줄로 연다(03 6-6 8번)
    List<Map<String, Object>> rows = requests(inspection, "TENANT");
    assertThat(rows).extracting(r -> r.get("status")).containsExactly("CLOSED", "WAITING");
    assertThat(rows.getFirst()).containsEntry("closed_reason", "SHARING_STOPPED");
    assertThat(inspectionStatus(inspection)).isEqualTo("REQUESTED");

    // 같은 키는 처음 결과, 새 요청이 기다리는 동안은 다시 보내지 않는다
    requestConfirm(tenant, inspection, "rerequest")
        .andExpect(status().isOk())
        .andExpect(header().string(InspectionController.REPLAYED, "true"));
    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", not(hasItem("request-confirm"))));
    requestConfirm(tenant, inspection, "again")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(requests(inspection, "TENANT")).hasSize(2);
    assertReplayed(inspection, InspectionStatus.REQUESTED, 2);
  }

  @Test
  void 내가_공유를_그만둔_동안은_SHARING_STOPPED이고_다시_공유하면_다시_보낸다() throws Exception {
    UUID inspection = requestedWith(1);
    stopSharingAndCloseRequests("TENANT");

    requestConfirm(tenant, inspection, "while-stopped")
        .andExpect(jsonPath("$.code").value("SHARING_STOPPED"));

    resumeSharing("TENANT");
    requestConfirm(tenant, inspection, "rerequest").andExpect(status().isOk());
    assertThat(requests(inspection, "TENANT"))
        .extracting(r -> r.get("status"))
        .containsExactly("CLOSED", "WAITING");
  }

  @Test
  void 잠긴_뒤_상대가_더한_항목의_방향은_상대가_다시_보내고_이미_답한_방향은_다시_보내지_않는다() throws Exception {
    UUID inspection = requestedWith(1);
    respond(landlord, firstItem(inspection, "TENANT"), "ack").andExpect(status().isOk());
    assertThat(inspectionStatus(inspection)).isEqualTo("LOCKED");
    addItem(landlord, inspection, "landlord-item");
    assertThat(requests(inspection, "LANDLORD"))
        .extracting(r -> r.get("status"))
        .containsExactly("WAITING");

    stopSharingAndCloseRequests("TENANT");
    resumeSharing("TENANT");

    // 세입자 방향은 답해서 닫혔으므로 다시 보낼 것이 없다
    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", not(hasItem("request-confirm"))));
    requestConfirm(tenant, inspection, "tenant-again")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));

    detail(landlord, inspection)
        .andExpect(jsonPath("$.availableActions", hasItem("request-confirm")));
    requestConfirm(landlord, inspection, "landlord-again")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LOCKED"));
    assertThat(requests(inspection, "LANDLORD"))
        .extracting(r -> r.get("status"))
        .containsExactly("CLOSED", "WAITING");
    assertThat(requests(inspection, "TENANT")).hasSize(1);
    assertReplayed(inspection, InspectionStatus.LOCKED, 2);
  }

  @Test
  void 다시_공유한_뒤_상대가_먼저_늦게_답했으면_다시_보내지_않는다() throws Exception {
    UUID inspection = requestedWith(1);
    stopSharingAndCloseRequests("LANDLORD");
    resumeSharing("LANDLORD");

    // 요청 없이도 늦게 답할 수 있다(03 1-4 늦은 답). 답하면 그 방향에 물을 것이 없다
    respond(landlord, firstItem(inspection, "TENANT"), "late").andExpect(status().isOk());

    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", not(hasItem("request-confirm"))));
    requestConfirm(tenant, inspection, "rerequest")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(requests(inspection, "TENANT")).hasSize(1);
  }

  @Test
  void 항목이_없는_점검도_하자_기록_없음_확인을_다시_묻는다() throws Exception {
    UUID inspection = requestedWith(0);
    stopSharingAndCloseRequests("LANDLORD");
    resumeSharing("LANDLORD");

    requestConfirm(tenant, inspection, "rerequest").andExpect(status().isOk());

    assertThat(requests(inspection, "TENANT"))
        .extracting(r -> r.get("status"))
        .containsExactly("CLOSED", "WAITING");
  }

  @Test
  void 거주_종료_뒤에도_정산_완료_전이면_다시_보내고_정산_완료_뒤에는_SETTLED다() throws Exception {
    UUID inspection = requestedWith(1);
    stopSharingAndCloseRequests("LANDLORD");
    resumeSharing("LANDLORD");
    // 거주 종료 뒤에도 두 점검 확인은 열 수 있다(03 1-4 "거주 종료 뒤", 03 K)
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", hasItem("request-confirm")));

    // 정산 완료 뒤면 보기만(03 1-4 "정산 완료 뒤면 없음"): 호실 단위 거절이 먼저다
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', settled_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        room);
    detail(tenant, inspection)
        .andExpect(jsonPath("$.availableActions", not(hasItem("request-confirm"))));
    requestConfirm(tenant, inspection, "settled")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SETTLED"));
    assertThat(requests(inspection, "TENANT")).hasSize(1);
  }

  // ---- 도구 ----

  /** 공유 중단 API(CONS-3)가 할 일: 자리를 공유 중단으로 바꾸고 같은 시각으로 요청을 닫는다(#370 A-6, Q4 범위). */
  private void stopSharingAndCloseRequests(String side) {
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
    transactions.executeWithoutResult(ignored -> {
      jdbc.update(
          "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
              + " WHERE room_record_id = ? AND side = ?",
          Timestamp.from(at),
          room,
          side);
      waits.closeAll(room, ClosedReason.SHARING_STOPPED, CloseAllScope.sharingStoppedKinds(), at);
    });
  }

  /** 다시 공유(CONS-3c): 연결됨으로 돌리고 그만둔 시각을 비운다({@code Party.resumeSharing}과 같음). */
  private void resumeSharing(String side) {
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', sharing_stopped_at = NULL"
            + " WHERE room_record_id = ? AND side = ?",
        room,
        side);
  }

  private void assertReplayed(UUID inspection, InspectionStatus expected, int requests) {
    List<ActionEntry> history =
        transactions.execute(ignored ->
            actions.findByRoom(room).stream()
                .filter(action -> ActionTarget.inspection(inspection).equals(action.target()))
                .filter(action -> InspectionTransitions.CHANGES.contains(action.type()))
                .toList());
    assertThat(history)
        .filteredOn(action -> action.type() == ActionType.REQUEST_INSPECTION_CONFIRM)
        .hasSize(requests);
    InspectionState replayed = Replay.fold(inspectionRules, history);
    assertThat(replayed.status()).isEqualTo(expected);
  }

  private List<Map<String, Object>> requests(UUID inspection, String requestedBy) {
    return jdbc.queryForList(
        """
        SELECT status, closed_reason FROM state.response_request
        WHERE inspection_id = ? AND kind = 'INSPECTION_CONFIRM' AND requested_by_side = ?
        ORDER BY created_at, id
        """,
        inspection,
        requestedBy);
  }

  private String inspectionStatus(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT status FROM state.inspection WHERE id = ?", String.class, inspection);
  }

  private UUID firstItem(UUID inspection, String addedBy) {
    return jdbc.queryForObject(
        "SELECT id FROM state.inspection_item WHERE inspection_id = ? AND added_by_side = ?"
            + " ORDER BY id LIMIT 1",
        UUID.class,
        inspection,
        addedBy);
  }

  private UUID requestedWith(int count) throws Exception {
    UUID inspection =
        created(
            mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "start")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_IN\"}")));
    for (int i = 0; i < count; i++) {
      addItem(tenant, inspection, "item" + i);
    }
    requestConfirm(tenant, inspection, "request").andExpect(status().isOk());
    return inspection;
  }

  private void addItem(UUID member, UUID inspection, String key) throws Exception {
    created(
        mvc.perform(
            post("/api/inspections/{id}/items", inspection)
                .with(loginAs(member))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"description\":\"벽지 찢어짐\",\"uploadTickets\":[]}")));
  }

  private ResultActions requestConfirm(UUID member, UUID inspection, String key) throws Exception {
    return mvc.perform(
        post("/api/inspections/{id}/request-confirm", inspection)
            .with(loginAs(member))
            .header("Idempotency-Key", key));
  }

  private ResultActions respond(UUID member, UUID item, String key) throws Exception {
    return mvc.perform(
        post("/api/inspection-items/{id}/respond", item)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"));
  }

  private ResultActions detail(UUID member, UUID inspection) throws Exception {
    return mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(member)));
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member
          (id, display_name, phone, phone_verified_at, sms_enabled, status, created_at, version)
        VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, true, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000)));
    return id;
  }

  private void connectedSeat(String side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId);
  }
}
