package com.chilsuitjo.back.repair.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import java.sql.Timestamp;
import java.time.Instant;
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
 * 재발 등록(06 REP-5d, 03 상태표 "재발", #918)을 보안·진짜 DB까지 띄워 본다. 처리 완료(양측) 건에서 같은 부위로 새 수리 건을 만들고, 이전 건은
 * 그대로다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만들어 섞이지 않게 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairRecurrenceApiTest {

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

  @Test
  void 양측_확인으로_끝난_건에서_같은_부위로_재발하면_이전_건을_가리키는_새_수리_건이_된다() throws Exception {
    UUID done = doneBoth();
    detail(done, landlord).andExpect(jsonPath("$.availableActions", hasItem("recur")));
    String before = snapshot(done);

    UUID again = recur(landlord, done, part).andExpect(status().isCreated()).andReturn().id();

    // 새 건은 처음부터다: 상대 확인·보충·이견 규칙이 그대로 열린다(재발 연결이 원인·실패를 정하지 않음)
    detail(again, tenant)
        .andExpect(jsonPath("$.previousCaseId").value(done.toString()))
        .andExpect(jsonPath("$.registeredBy").value("LANDLORD"))
        .andExpect(jsonPath("$.status").value("NOT_STARTED"))
        .andExpect(jsonPath("$.defect.ack").value("PENDING"))
        .andExpect(jsonPath("$.money.status").value("UNDECIDED"))
        .andExpect(jsonPath("$.content.roomPartId").value(part.toString()))
        .andExpect(jsonPath("$.content.title").value("또 샘"))
        .andExpect(jsonPath("$.photos.length()").value(1))
        .andExpect(jsonPath("$.availableActions", hasItem("respond")))
        .andExpect(jsonPath("$.availableActions", not(hasItem("recur"))));
    // 이전 건의 내용·상태·사진·행동은 그대로다
    org.junit.jupiter.api.Assertions.assertEquals(before, snapshot(done));
    detail(done, tenant)
        .andExpect(jsonPath("$.previousCaseId").doesNotExist())
        .andExpect(jsonPath("$.status").value("DONE"))
        .andExpect(jsonPath("$.closedBy").value("BOTH"));
    // 연결은 행동 기록에도 남는다(REP-10 다시 계산)
    org.junit.jupiter.api.Assertions.assertEquals(
        done.toString(),
        jdbc.queryForObject(
            "SELECT payload->>'previousCaseId' FROM record.action"
                + " WHERE repair_case_id = ? AND type = 'REGISTER'",
            String.class,
            again));
  }

  @Test
  void 같은_키로_다시_보내면_재발_건을_하나만_만든다() throws Exception {
    // 중복 제출은 기존 Idempotency-Key로 막는다(06 4-0). 두 번째는 처음 만든 건을 돌려준다
    UUID done = doneBoth();
    UUID first = recur(tenant, done, part, "rec-same").andReturn().id();
    UUID again = recur(tenant, done, part, "rec-same").andReturn().id();
    org.junit.jupiter.api.Assertions.assertEquals(first, again);
    org.junit.jupiter.api.Assertions.assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT count(*) FROM state.repair_case WHERE previous_case_id = ?",
            Integer.class,
            done));
  }

  @Test
  void 일반_하자_등록은_연결이_없다() throws Exception {
    UUID plain = register(tenant, part);
    detail(plain, tenant).andExpect(jsonPath("$.previousCaseId").doesNotExist());
    org.junit.jupiter.api.Assertions.assertNull(
        jdbc.queryForObject(
            "SELECT payload->>'previousCaseId' FROM record.action"
                + " WHERE repair_case_id = ? AND type = 'REGISTER'",
            String.class,
            plain));
  }

  @Test
  void 같은_이전_건에서_여러_번_재발할_수_있고_양측_확인으로_끝난_재발에서도_다시_재발한다() throws Exception {
    UUID done = doneBoth();
    UUID first = recur(tenant, done, part).andExpect(status().isCreated()).andReturn().id();
    recur(landlord, done, part).andExpect(status().isCreated());
    close(first, landlord);

    UUID second = recur(tenant, first, part).andExpect(status().isCreated()).andReturn().id();
    detail(second, tenant).andExpect(jsonPath("$.previousCaseId").value(first.toString()));
  }

  @Test
  void 양측_확인으로_끝나지_않은_건은_INVALID_STATE이고_재발_버튼이_없다() throws Exception {
    UUID open = register(tenant, part);
    detail(open, tenant).andExpect(jsonPath("$.availableActions", not(hasItem("recur"))));
    recur(tenant, open, part).andExpect(status().isConflict()).andCode("INVALID_STATE");

    respond(open, landlord).andExpect(status().isOk());
    act(open, tenant, "start").andExpect(status().isOk());
    act(open, tenant, "request-close").andExpect(status().isOk());
    // 종료 확인 대기도 아직 끝나지 않았다
    recur(landlord, open, part).andCode("INVALID_STATE");
    org.junit.jupiter.api.Assertions.assertEquals(1, casesInRoom());
  }

  @Test
  void 없는_건과_다른_호실의_건은_NOT_FOUND다() throws Exception {
    recur(tenant, UUID.randomUUID(), part).andExpect(status().isNotFound()).andCode("NOT_FOUND");

    UUID mine = room;
    UUID otherDone = inOtherRoom(this::doneBoth);
    room = mine;
    recur(tenant, otherDone, part).andExpect(status().isNotFound()).andCode("NOT_FOUND");
    org.junit.jupiter.api.Assertions.assertEquals(0, casesInRoom());
  }

  @Test
  void 부위가_이전_건과_다르면_VALIDATION_FAILED이고_다른_곳은_일반_하자_등록이다() throws Exception {
    UUID done = doneBoth();
    UUID wall = otherPart();
    recur(tenant, done, wall).andExpect(status().isBadRequest()).andCode("VALIDATION_FAILED");
    register(tenant, wall);
    org.junit.jupiter.api.Assertions.assertEquals(2, casesInRoom());
  }

  @Test
  void 이전_부위를_숨겼으면_다른_부위로_잇지_않고_VALIDATION_FAILED이며_버튼도_없다() throws Exception {
    UUID done = doneBoth();
    jdbc.update("UPDATE state.room_part SET hidden_at = CURRENT_TIMESTAMP WHERE id = ?", part);
    detail(done, tenant).andExpect(jsonPath("$.availableActions", not(hasItem("recur"))));
    recur(tenant, done, part).andCode("VALIDATION_FAILED");
  }

  @Test
  void 공유를_그만둔_사람의_재발은_하자_등록처럼_상대에게_보이지_않는다() throws Exception {
    // 조건은 하자 등록과 같다(03 상태표 "재발"): 그만둔 뒤 등록한 건은 상대가 볼 수 없다(03 불변식 18)
    UUID done = doneBoth();
    stopSharing(PartySide.TENANT, Timestamp.from(Instant.now()));
    detail(done, tenant).andExpect(jsonPath("$.availableActions", hasItem("recur")));
    UUID again = recur(tenant, done, part).andExpect(status().isCreated()).andReturn().id();
    detail(again, tenant).andExpect(jsonPath("$.previousCaseId").value(done.toString()));
    detail(again, landlord).andExpect(status().isNotFound());
  }

  @Test
  void 끝나기_전에_공유를_그만두면_그_뒤_상대가_종료를_확인해도_그만둔_사람에게는_재발_버튼이_없고_INVALID_STATE다() throws Exception {
    // #941 리뷰: 재발 판단은 그만둔 사람에게 보이는 상태(그 시각으로 고정)로 한다(03 6-6 9번, 불변식 18).
    // 지금 상태 행으로 보면 그만둔 뒤 상대가 종료를 확인한 사실이 버튼과 등록 성공으로 드러난다
    UUID closing = register(tenant, part);
    respond(closing, landlord).andExpect(status().isOk());
    act(closing, tenant, "start").andExpect(status().isOk());
    act(closing, tenant, "request-close").andExpect(status().isOk());
    stopSharing(PartySide.TENANT, Timestamp.from(Instant.now()));
    act(closing, landlord, "confirm-close").andExpect(status().isOk());

    detail(closing, tenant)
        .andExpect(jsonPath("$.status").value("CLOSE_WAIT"))
        .andExpect(jsonPath("$.availableActions", not(hasItem("recur"))));
    recur(tenant, closing, part).andExpect(status().isConflict()).andCode("INVALID_STATE");
    org.junit.jupiter.api.Assertions.assertEquals(1, casesInRoom());
  }

  @Test
  void 상대가_공유를_그만둔_뒤_등록한_건은_재발의_이전_건으로_쓸_수_없다() throws Exception {
    // 보이지 않는 건은 있는지 드러내지 않는다(NOT_FOUND, 상세와 같음)
    stopSharing(PartySide.TENANT, Timestamp.from(Instant.now()));
    UUID hidden = register(tenant, part);
    recur(landlord, hidden, part).andExpect(status().isNotFound()).andCode("NOT_FOUND");
  }

  @Test
  void 거주가_끝나면_재발할_수_없고_버튼도_없다() throws Exception {
    UUID done = doneBoth();
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    detail(done, tenant).andExpect(jsonPath("$.availableActions", not(hasItem("recur"))));
    recur(tenant, done, part).andCode("ROOM_ENDED");
  }

  // ---- 도우미 ----

  /** 세입자가 등록하고 양측 확인으로 끝낸 수리 건. */
  private UUID doneBoth() throws Exception {
    UUID caseId = register(tenant, part);
    respond(caseId, landlord).andExpect(status().isOk());
    close(caseId, landlord);
    return caseId;
  }

  /** 하자 응답이 끝난 건을 처리 중 → 종료 요청(세입자) → 종료 확인(상대)으로 끝낸다. */
  private void close(UUID caseId, UUID confirmer) throws Exception {
    UUID requester = confirmer.equals(landlord) ? tenant : landlord;
    if (!"ACK".equals(ack(caseId))) {
      respond(caseId, confirmer.equals(landlord) && registeredByTenant(caseId) ? landlord : tenant)
          .andExpect(status().isOk());
    }
    act(caseId, requester, "start").andExpect(status().isOk());
    act(caseId, requester, "request-close").andExpect(status().isOk());
    act(caseId, confirmer, "confirm-close").andExpect(status().isOk());
  }

  private String ack(UUID caseId) {
    return jdbc.queryForObject(
        "SELECT defect_ack FROM state.repair_case WHERE id = ?", String.class, caseId);
  }

  private boolean registeredByTenant(UUID caseId) {
    return "TENANT"
        .equals(
            jdbc.queryForObject(
                "SELECT created_by_side FROM state.repair_case WHERE id = ?",
                String.class,
                caseId));
  }

  /** 이전 건의 상태 행·판·사진·행동 수를 한 줄로(재발 전후 비교). */
  private String snapshot(UUID caseId) {
    return jdbc.queryForObject(
        """
        SELECT concat_ws('|', c.status, c.closed_by, c.defect_ack, c.money_status,
          c.current_content_id, c.version,
          (SELECT count(*) FROM record.repair_content WHERE repair_case_id = c.id),
          (SELECT count(*) FROM record.photo WHERE repair_case_id = c.id),
          (SELECT count(*) FROM record.action WHERE repair_case_id = c.id))
        FROM state.repair_case c WHERE c.id = ?
        """,
        String.class,
        caseId);
  }

  private int casesInRoom() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.repair_case WHERE room_record_id = ?", Integer.class, room);
  }

  private interface Make {
    UUID make() throws Exception;
  }

  /** 다른 호실을 만들어 그 안에서 만든 것을 돌려준다(같은 두 회원, 같은 이름의 부위). 부르는 쪽이 room을 되돌린다. */
  private UUID inOtherRoom(Make make) throws Exception {
    UUID keepPart = part;
    room = insertRoom();
    part = part();
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
    UUID made = make.make();
    part = keepPart;
    return made;
  }

  private UUID otherPart() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '벽'
        """,
        id,
        room);
    return id;
  }

  private Created recur(UUID who, UUID previous, UUID roomPart) throws Exception {
    return recur(who, previous, roomPart, "rec-" + UUID.randomUUID());
  }

  private Created recur(UUID who, UUID previous, UUID roomPart, String key) throws Exception {
    return new Created(
        mvc.perform(
            post("/api/rooms/{id}/repair-cases", room)
                .with(loginAs(who))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + roomPart
                        + "\",\"title\":\"또 샘\",\"previousCaseId\":\""
                        + previous
                        + "\",\"uploadTickets\":[\""
                        + UUID.randomUUID()
                        + "\"]}")));
  }

  private UUID register(UUID who, UUID roomPart) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(who))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + roomPart
                            + "\",\"title\":\"천장 누수\",\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  /** 상대 측이 하자에 맞아요. */
  private ResultActions respond(UUID caseId, UUID who) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/respond", caseId)
            .with(loginAs(who))
            .header("Idempotency-Key", "res-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"));
  }

  /** 등록 결과를 받아 상태·오류 코드를 보고 새 ID를 꺼낸다. */
  private record Created(ResultActions result) {
    Created andExpect(org.springframework.test.web.servlet.ResultMatcher m) throws Exception {
      result.andExpect(m);
      return this;
    }

    Created andCode(String code) throws Exception {
      result.andExpect(jsonPath("$.code").value(code));
      return this;
    }

    Created andReturn() {
      return this;
    }

    UUID id() throws Exception {
      String body = result.andReturn().getResponse().getContentAsString();
      return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    }
  }

  private ResultActions act(UUID caseId, UUID memberId, String action) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/" + action, caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", action + "-" + UUID.randomUUID()));
  }

  private void stopSharing(PartySide side, Timestamp at) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = ?",
        at,
        room,
        side.name());
  }

  private ResultActions detail(UUID caseId, UUID memberId) throws Exception {
    return mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(memberId)));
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

  /** 기본 목록(V7)에서 복사된 "방 › 천장". 공유를 그만둔 뒤 하자 등록은 보이는 부위로 판단해(#183) 실제 호실처럼 템플릿을 가리킨다. */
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
