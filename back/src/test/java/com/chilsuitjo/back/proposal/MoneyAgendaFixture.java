package com.chilsuitjo.back.proposal;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 수리비 부담 안건(06 MONEY-3) 테스트 준비물. 호실·두 당사자·수리 건을 행으로 넣고, 제안·동의·이견·철회는 실제 API로 부른다. 테스트마다 새로 만들어 호실이
 * 섞이지 않게 한다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 테스트에 {@code @Transactional}을 두지 않는다(기존 {@code RepairProposalApiTest}와
 * 같음).
 */
public final class MoneyAgendaFixture {

  private final MockMvc mvc;
  private final JdbcTemplate jdbc;
  private final PlatformTransactionManager transactionManager;

  public final UUID room;
  public final UUID tenant;
  public final UUID landlord;
  public final UUID repair;

  public MoneyAgendaFixture(
      MockMvc mvc, JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
    this.mvc = mvc;
    this.jdbc = jdbc;
    this.transactionManager = transactionManager;
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = insertRoom();
    tenant = member();
    landlord = member();
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
    repair = insertRepair();
  }

  public AgendaRef agenda() {
    return new AgendaRef(AgendaKind.REPAIR_BURDEN, repair);
  }

  /** 제안 응답 요청은 제안이 아니라 안건(수리 건)을 가리킨다(05 {@code response_request}). */
  public RequestTarget agendaRequest() {
    return RequestTarget.of(TargetKind.REPAIR_CASE, repair);
  }

  // ---- API ----

  public ResultActions propose(UUID memberId, String key, String body) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/proposals", repair)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  /** 제안하고 만든 제안 ID를 돌려준다. */
  public UUID proposed(UUID memberId, String key, String body) throws Exception {
    return idOf(propose(memberId, key, body).andReturn());
  }

  public ResultActions agree(UUID proposal, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/agree", proposal)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key));
  }

  public ResultActions dispute(UUID proposal, UUID memberId, String key, String reason)
      throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/dispute", proposal)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"" + reason + "\"}"));
  }

  /** 06 4-6 {@code /withdraw}: 본문 없음. */
  public ResultActions withdraw(UUID proposal, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/withdraw", proposal)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key));
  }

  // ---- 본문 ----

  /** 집주인·세입자 줄로 나눈 안. 0원 줄은 넣지 않는다. */
  public static String split(long landlordAmount, long tenantAmount) {
    StringBuilder lines = new StringBuilder();
    if (landlordAmount > 0) {
      lines.append("{\"kind\":\"LANDLORD\",\"amount\":").append(landlordAmount).append('}');
    }
    if (tenantAmount > 0) {
      if (!lines.isEmpty()) {
        lines.append(',');
      }
      lines.append("{\"kind\":\"TENANT\",\"amount\":").append(tenantAmount).append('}');
    }
    return "{\"lines\":[" + lines + "],\"noCost\":false}";
  }

  public static String noCost() {
    return "{\"lines\":[],\"noCost\":true}";
  }

  /** 본문에 화면이 본 기다리는 안({@code seenProposalId}, 06 4-6)을 더한다. */
  public static String seen(String body, UUID seenProposalId) {
    return body.substring(0, body.length() - 1) + ",\"seenProposalId\":\"" + seenProposalId + "\"}";
  }

  public static UUID idOf(MvcResult result) throws Exception {
    return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
  }

  // ---- 행 읽기 ----

  public Map<String, Object> caseRow() {
    return jdbc.queryForMap("SELECT * FROM state.repair_case WHERE id = ?", repair);
  }

  public Map<String, Object> proposalRow(UUID proposal) {
    return jdbc.queryForMap("SELECT * FROM record.proposal WHERE id = ?", proposal);
  }

  public List<Map<String, Object>> actions(UUID proposal, String type) {
    return jdbc.queryForList(
        "SELECT * FROM record.action WHERE proposal_id = ? AND type = ?", proposal, type);
  }

  public long countProposals() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.proposal WHERE repair_case_id = ?", Long.class, repair);
  }

  public long countActions() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ?", Long.class, room);
  }

  /** 이 호실의 행동 종류(남긴 순서). */
  public List<String> actionTypes() {
    return jdbc.queryForList(
        "SELECT type FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
        String.class,
        room);
  }

  /** 이 호실에 저장된 서비스 안 알림({@code state.in_app_notification}, 저장 순서). */
  public List<Map<String, Object>> inAppNotifications() {
    return jdbc.queryForList(
        "SELECT member_id, kind, topic, target_kind, target_id, response_request_id"
            + " FROM state.in_app_notification WHERE room_record_id = ? ORDER BY created_at, id",
        room);
  }

  /** 그 측 자리의 상태를 바꾼다(공유 중단·탈퇴·연결 전처럼 API로 바로 만들기 어려운 자리). */
  public void setParty(PartySide side, String status, UUID memberId, boolean sharingStopped) {
    jdbc.update(
        """
        UPDATE state.party
           SET status = ?, member_id = ?,
               sharing_stopped_at = CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END
         WHERE room_record_id = ? AND side = ?
        """,
        status,
        memberId,
        sharingStopped,
        room,
        side.name());
  }

  /** 그 호실 회원이 아닌 회원. */
  public UUID stranger() {
    return member();
  }

  // ---- 행 넣기 ----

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

  /** 세입자가 등록한 수리 건(첫 판 포함). 하자 등록 API를 거치지 않고 행만 넣는다. */
  private UUID insertRepair() {
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '방', '천장', 0, CURRENT_TIMESTAMP, 0)
        """,
        part,
        room);
    UUID id = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    // 머리와 첫 판은 서로를 가리켜(지연 FK) 한 트랜잭션에 넣어야 커밋 때 검사를 지난다
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(tx -> {
          jdbc.update(
              """
              INSERT INTO state.repair_case (id, room_record_id, current_content_id, status,
                defect_ack, money_status, created_by_side, created_at, version)
              VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT',
                CURRENT_TIMESTAMP, 0)
              """,
              id,
              room,
              content);
          jdbc.update(
              """
              INSERT INTO record.repair_content (id, room_record_id, repair_case_id, no,
                room_part_id, title, created_by_side, created_at)
              VALUES (?, ?, ?, 1, ?, '천장 누수', 'TENANT', CURRENT_TIMESTAMP)
              """,
              content,
              room,
              id,
              part);
        });
    return id;
  }
}
