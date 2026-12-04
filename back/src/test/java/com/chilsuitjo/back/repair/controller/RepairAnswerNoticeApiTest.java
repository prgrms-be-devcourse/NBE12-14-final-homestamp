package com.chilsuitjo.back.repair.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import java.util.List;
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
 * 상대의 답·상태 변경 알려 줌(03 K "알려 줌", 03 D 334·335·366·372·388 "서비스 안 알림", #G1)을 보안·pipeline·진짜
 * 저장(PostgreSQL)까지 띄워 본다. 받는 사람(행동한 측의 상대 한 사람), 대상(수리 건), 만들지 않는 경우(자기 자신·종료 확인·공유 중단·혼자 쓰는 호실·실패한
 * 요청·같은 키 재시도)를 확인한다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만들어 섞이지 않게 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairAnswerNoticeApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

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
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
  }

  // ---- 하자 답(03 D 334·335) ----

  @Test
  void 하자에_맞아요로_답하면_등록한_측에게만_DEFECT_CONFIRMED가_수리_건을_가리켜_간다() throws Exception {
    UUID caseId = register();

    respond(caseId, landlord, "ACK", null);

    assertThat(notices(tenant))
        .containsExactly(new Notice(InAppTopic.DEFECT_CONFIRMED, "REPAIR_CASE", caseId));
    assertThat(notices(landlord)).isEmpty();
  }

  @Test
  void 더_필요해요와_사실과_달라요는_각자의_주제로_간다() throws Exception {
    UUID needMore = register();
    UUID disputed = register();

    respond(needMore, landlord, "NEED_MORE", "사진이 흐려요");
    respond(disputed, landlord, "DISPUTE", "원래 있던 자국이에요");

    assertThat(notices(tenant))
        .containsExactly(
            new Notice(InAppTopic.DEFECT_MORE_REQUESTED, "REPAIR_CASE", needMore),
            new Notice(InAppTopic.DEFECT_DISPUTED, "REPAIR_CASE", disputed));
  }

  // ---- 수리 진행(03 D 366·371·372) ----

  @Test
  void 수리를_시작하면_상대에게만_REPAIR_STARTED가_간다() throws Exception {
    UUID caseId = register();

    act(caseId, tenant, "start", null).andExpect(status().isOk());

    assertThat(notices(landlord))
        .containsExactly(new Notice(InAppTopic.REPAIR_STARTED, "REPAIR_CASE", caseId));
    assertThat(notices(tenant)).isEmpty();
  }

  @Test
  void 아직_안_됐어요와_종료_확인은_모두_종료를_요청한_측에게_간다() throws Exception {
    UUID caseId = register();
    act(caseId, tenant, "start", null).andExpect(status().isOk());
    act(caseId, landlord, "request-close", null).andExpect(status().isOk());

    act(caseId, tenant, "not-yet", "{\"reason\":\"아직 물이 새요\"}").andExpect(status().isOk());

    assertThat(notices(landlord))
        .containsExactly(
            new Notice(InAppTopic.REPAIR_STARTED, "REPAIR_CASE", caseId),
            new Notice(InAppTopic.REPAIR_NOT_DONE, "REPAIR_CASE", caseId));

    // 다시 종료를 요청하고 이번에는 맞아요(종료 확인, 처리 완료(양측)): 긍정 답도 요청한 측에 간다(사용자 결정 2026-12-03)
    act(caseId, landlord, "request-close", null).andExpect(status().isOk());
    act(caseId, tenant, "confirm-close", null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DONE"));
    assertThat(notices(landlord))
        .containsExactly(
            new Notice(InAppTopic.REPAIR_STARTED, "REPAIR_CASE", caseId),
            new Notice(InAppTopic.REPAIR_NOT_DONE, "REPAIR_CASE", caseId),
            new Notice(InAppTopic.REPAIR_CLOSE_CONFIRMED, "REPAIR_CASE", caseId));
    assertThat(notices(tenant)).isEmpty();
  }

  @Test
  void 종료_확인과_함께_하자_맞아요를_남기면_두_사건이_따로_한_줄씩_가고_재시도해도_늘지_않는다() throws Exception {
    // REP-3a: 하자 인정이 확인 기다림인 채 종료 확인을 받으면 같은 요청에 하자 맞아요도 남는다. 묶지 않고 두 줄(NOTI-7b 묶음 주제 아님)
    UUID caseId = register();
    act(caseId, tenant, "start", null).andExpect(status().isOk());
    act(caseId, tenant, "request-close", null).andExpect(status().isOk());

    String body = "{\"alsoAckDefect\":true,\"seenVersionNo\":1}";
    actWithKey(caseId, landlord, "confirm-close", "both", body).andExpect(status().isOk());
    actWithKey(caseId, landlord, "confirm-close", "both", body).andExpect(status().isOk());

    assertThat(notices(tenant))
        .containsExactlyInAnyOrder(
            new Notice(InAppTopic.REPAIR_CLOSE_CONFIRMED, "REPAIR_CASE", caseId),
            new Notice(InAppTopic.DEFECT_CONFIRMED, "REPAIR_CASE", caseId));
    assertThat(notices(landlord))
        .containsExactly(new Notice(InAppTopic.REPAIR_STARTED, "REPAIR_CASE", caseId));
  }

  @Test
  void 혼자_종료한_건을_나중에_연결된_상대가_늦게_종료_확인하면_혼자_종료한_측에게_간다() throws Exception {
    // 03 D 375 늦게 종료 확인도 같은 CONFIRM_CLOSE다. 처음부터 물을 상대가 없어 혼자 끝냈고 그때는 알림이 없다
    jdbc.update(
        "UPDATE state.party SET status = 'EMPTY', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    UUID caseId = register();
    act(caseId, tenant, "start", null).andExpect(status().isOk());
    act(caseId, tenant, "close-alone", null).andExpect(status().isOk());
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', member_id = ?, connected_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        landlord,
        room);

    act(caseId, landlord, "confirm-close", null).andExpect(status().isOk());

    assertThat(notices(tenant))
        .containsExactly(new Notice(InAppTopic.REPAIR_CLOSE_CONFIRMED, "REPAIR_CASE", caseId));
    assertThat(notices(landlord)).isEmpty();
  }

  // ---- 원인 설명 응답(03 D 388) ----

  @Test
  void 원인_설명에_답하면_설명을_쓴_측에게_CAUSE_NOTE_ANSWERED가_상위_수리_건을_가리켜_간다() throws Exception {
    UUID caseId = register();
    UUID noteId =
        created(
            mvc.perform(
                    post("/api/repair-cases/{id}/cause-notes", caseId)
                        .with(loginAs(tenant))
                        .header("Idempotency-Key", "n-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"윗집 배관 같아요\",\"basis\":\"GUESS\"}"))
                .andExpect(status().isCreated()));

    mvc.perform(
            post("/api/cause-notes/{id}/respond", noteId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "cr-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"NEED_MORE\",\"reason\":\"근거 사진이 필요해요\"}"))
        .andExpect(status().isOk());

    assertThat(notices(tenant))
        .containsExactly(new Notice(InAppTopic.CAUSE_NOTE_ANSWERED, "REPAIR_CASE", caseId));
    assertThat(notices(landlord)).isEmpty();
  }

  // ---- 만들지 않는 경우 ----

  @Test
  void 같은_키로_다시_보내도_알림은_한_줄이고_실패한_요청은_알림을_남기지_않는다() throws Exception {
    UUID caseId = register();

    actWithKey(caseId, tenant, "start", "same", null).andExpect(status().isOk());
    actWithKey(caseId, tenant, "start", "same", null).andExpect(status().isOk());
    // 이미 시작한 건을 다시 시작하면 거절되고 알림도 없다
    act(caseId, landlord, "start", null).andExpect(status().isConflict());

    assertThat(notices(landlord))
        .containsExactly(new Notice(InAppTopic.REPAIR_STARTED, "REPAIR_CASE", caseId));
    assertThat(notices(tenant)).isEmpty();
  }

  @Test
  void 어느_쪽이든_공유_중단_제한이_살아_있으면_만들지_않는다() throws Exception {
    UUID byTenantStop = register();
    UUID byLandlordStop = register();

    // 세입자가 공유를 그만둔 뒤 남은 집주인이 답해도 그만둔 세입자에게 가지 않는다
    stopSharing(PartySide.TENANT);
    respond(byTenantStop, landlord, "NEED_MORE", "사진이 흐려요");
    assertThat(notices(tenant)).isEmpty();

    // 집주인이 그만둔 쪽이어도(제한은 양방향) 세입자의 시작이 그만둔 집주인에게 가지 않는다
    resumeSharing(PartySide.TENANT);
    stopSharing(PartySide.LANDLORD);
    act(byLandlordStop, tenant, "start", null).andExpect(status().isOk());
    assertThat(notices(landlord)).isEmpty();
  }

  @Test
  void 상대가_연결되지_않은_혼자_쓰는_호실에서는_만들지_않는다() throws Exception {
    jdbc.update(
        "UPDATE state.party SET status = 'EMPTY', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    UUID caseId = register();

    act(caseId, tenant, "start", null).andExpect(status().isOk());

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.in_app_notification WHERE room_record_id = ?",
                Long.class,
                room))
        .isZero();
  }

  // ---- 준비물 ----

  private record Notice(InAppTopic topic, String targetKind, UUID targetId) {}

  /** 이 회원에게 이 호실에서 저장된 서비스 안 알림(저장 순서). */
  private List<Notice> notices(UUID memberId) {
    return jdbc.query(
        "SELECT topic, target_kind, target_id FROM state.in_app_notification"
            + " WHERE member_id = ? AND room_record_id = ? ORDER BY created_at, id",
        (rs, i) ->
            new Notice(
                InAppTopic.valueOf(rs.getString("topic")),
                rs.getString("target_kind"),
                rs.getObject("target_id", UUID.class)),
        memberId,
        room);
  }

  private void stopSharing(PartySide side) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND side = ?",
        room,
        side.name());
  }

  private void resumeSharing(PartySide side) {
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', sharing_stopped_at = NULL"
            + " WHERE room_record_id = ? AND side = ?",
        room,
        side.name());
  }

  private static UUID created(ResultActions result) throws Exception {
    String body = result.andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions act(UUID caseId, UUID memberId, String action, String json)
      throws Exception {
    return actWithKey(caseId, memberId, action, action + "-" + UUID.randomUUID(), json);
  }

  private ResultActions actWithKey(
      UUID caseId, UUID memberId, String action, String key, String json) throws Exception {
    var request =
        post("/api/repair-cases/{id}/" + action, caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key);
    if (json != null) {
      request = request.contentType(MediaType.APPLICATION_JSON).content(json);
    }
    return mvc.perform(request);
  }

  private void respond(UUID caseId, UUID memberId, String answer, String reason) throws Exception {
    String json =
        "{\"answer\":\""
            + answer
            + "\""
            + (reason == null ? "" : ",\"reason\":\"" + reason + "\"")
            + ",\"seenVersionNo\":1}";
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(memberId))
                .header("Idempotency-Key", "res-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json))
        .andExpect(status().isOk());
  }

  /** 세입자가 사진 한 장으로 하자를 등록하고 수리 건 ID를 돌려준다. */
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
                            + "\",\"title\":\"천장 누수\",\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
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

  private void seat(PartySide side, UUID memberId) {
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

  private UUID part() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '안방', '천장', 0, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room);
    return id;
  }
}
