package com.chilsuitjo.back.settlement.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import java.sql.Date;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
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
 * 06 SET-2 정산 항목 직접 입력·빼기·[바꾸기](4-8 {@code items}·{@code exclude}·{@code proposals}, 답은 {@code
 * /api/proposals/{id}/agree}·{@code dispute})를 보안·pipeline·진짜 돈 안건 장치·PostgreSQL까지 띄워 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettlementItemApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID settlement;

  @BeforeEach
  void setUp() throws Exception {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = room();
    tenant = member();
    landlord = member();
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
    settlement =
        created(
            mvc.perform(
                post("/api/rooms/{id}/settlement", room)
                    .with(loginAs(landlord))
                    .header("Idempotency-Key", "open")));
  }

  @Test
  void SET_2_직접_입력하면_항목과_첫_안이_한_요청에_남고_상대에게_확인_요청이_간다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 찢어짐"));

    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM state.settlement_item WHERE id = ?", item);
    assertThat(row)
        .containsEntry("source", "MANUAL")
        .containsEntry("category", "벽지 손상")
        .containsEntry("status", "PENDING");
    UUID proposal = (UUID) row.get("current_proposal_id");
    assertThat(proposal).isNotNull();
    assertThat(jdbc.queryForMap("SELECT * FROM record.proposal WHERE id = ?", proposal))
        .containsEntry("settlement_item_id", item)
        .containsEntry("reason", "벽지 찢어짐")
        .containsEntry("exclude", false)
        .containsEntry("round", 1);
    assertThat(
            jdbc.queryForMap("SELECT * FROM record.proposal_line WHERE proposal_id = ?", proposal))
        .containsEntry("line_kind", "DEDUCT")
        .containsEntry("amount", 50_000L);
    assertThat(
            jdbc.queryForList(
                "SELECT type FROM record.action WHERE room_record_id = ? AND type IN"
                    + " ('ADD_SETTLEMENT_ITEM', 'PROPOSE') ORDER BY room_seq",
                String.class,
                room))
        .containsExactly("ADD_SETTLEMENT_ITEM", "PROPOSE");
    assertThat(request(item, PartySide.LANDLORD)).contains(RequestStatus.WAITING);
    assertThat(snapshotNo()).isEqualTo(2);

    detail(tenant)
        .andExpect(jsonPath("$.items[0].id").value(item.toString()))
        .andExpect(jsonPath("$.items[0].status").value("PENDING"))
        .andExpect(jsonPath("$.items[0].agreed").doesNotExist())
        .andExpect(jsonPath("$.items[0].waiting.proposalId").value(proposal.toString()))
        .andExpect(jsonPath("$.items[0].waiting.exclude").value(false))
        .andExpect(jsonPath("$.items[0].waiting.terms.direction").value("DEDUCT"))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting.terms.reason").value("벽지 찢어짐"))
        .andExpect(jsonPath("$.items[0].waiting.availableActions", contains("agree", "dispute")))
        // 상대가 낸 안이 기다리면 빼기·바꾸기가 없다(역제안 없음)
        .andExpect(jsonPath("$.items[0].availableActions").isEmpty())
        .andExpect(jsonPath("$.availableActions", hasItem("items")));
    detail(landlord)
        .andExpect(jsonPath("$.items[0].waiting.availableActions").isEmpty())
        .andExpect(jsonPath("$.items[0].availableActions", contains("exclude", "proposals")));
  }

  @Test
  void 상대가_맞아요를_누르면_합의된다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 찢어짐"));

    agree(tenant, waitingOf(item), "ok").andExpect(status().isOk());

    assertThat(itemStatus(item)).isEqualTo("AGREED");
    assertThat(request(item, PartySide.LANDLORD)).contains(RequestStatus.ANSWERED);
    detail(tenant)
        .andExpect(jsonPath("$.items[0].status").value("AGREED"))
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting").doesNotExist())
        .andExpect(jsonPath("$.items[0].availableActions", contains("exclude", "proposals")));
  }

  @Test
  void SET_2b_빼기는_상대가_확인하기_전에는_빠지지_않는다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 찢어짐"));
    agree(tenant, waitingOf(item), "ok").andExpect(status().isOk());

    UUID exclude = created(exclude(tenant, item, "ex", "원래 있던 자국이에요", null));

    assertThat(itemStatus(item)).isEqualTo("AGREED");
    detail(landlord)
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting.exclude").value(true))
        .andExpect(jsonPath("$.items[0].waiting.terms.reason").value("원래 있던 자국이에요"));

    agree(landlord, exclude, "ok-ex").andExpect(status().isOk());

    assertThat(itemStatus(item)).isEqualTo("EXCLUDED");
    detail(tenant)
        .andExpect(jsonPath("$.items[0].status").value("EXCLUDED"))
        .andExpect(jsonPath("$.items[0].availableActions").isEmpty());
    // 제외된 항목은 끝난 안건이다
    change(landlord, item, "again", "DEDUCT", 10_000, "다시", null).andExpect(status().isConflict());
  }

  @Test
  void SET_2d_합의_뒤_바꾸기는_상대가_동의할_때까지_지금_합의가_쓰인다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));
    agree(tenant, waitingOf(item), "ok").andExpect(status().isOk());

    UUID changeId = created(change(landlord, item, "c1", "DEDUCT", 40_000, "벽지 일부 찢어짐", null));

    detail(tenant)
        .andExpect(jsonPath("$.items[0].status").value("AGREED"))
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(40_000));

    agree(tenant, changeId, "ok2").andExpect(status().isOk());
    detail(tenant)
        .andExpect(jsonPath("$.items[0].agreed.amount").value(40_000))
        .andExpect(jsonPath("$.items[0].agreed.reason").value("벽지 일부 찢어짐"));
  }

  @Test
  void SET_2e_답_전에_여러_번_바꿔도_요청은_하나이고_회차는_그대로다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));
    UUID first = waitingOf(item);

    UUID second = created(change(landlord, item, "c1", "DEDUCT", 45_000, "다시 보니", first));
    UUID third = created(change(landlord, item, "c2", "ADD", 10_000, "오히려 더 줘야", second));

    assertThat(waitingOf(item)).isEqualTo(third);
    assertThat(jdbc.queryForMap("SELECT * FROM record.proposal WHERE id = ?", third))
        .containsEntry("replaces_id", second)
        .containsEntry("round", 1);
    assertThat(request(item, PartySide.LANDLORD)).contains(RequestStatus.WAITING);
    detail(tenant)
        .andExpect(jsonPath("$.items[0].waiting.terms.direction").value("ADD"))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(10_000));
  }

  @Test
  void 상대가_낸_안이_기다리면_빼기를_내지_못한다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));

    exclude(tenant, item, "ex", "아니에요", null).andExpect(status().isConflict());
  }

  @Test
  void 사유가_없으면_REASON_REQUIRED이고_항목도_생기지_않는다() throws Exception {
    addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, " ").andExpect(status().isBadRequest());

    assertThat(count("state.settlement_item")).isZero();
    assertThat(snapshotNo()).isEqualTo(1);
  }

  @Test
  void 방향이_공제_추가가_아니거나_종류가_없거나_금액이_1보다_작으면_VALIDATION_FAILED다() throws Exception {
    addItem(landlord, "a", "DEPOSIT", "벽지", 50_000, "사유").andExpect(status().isBadRequest());
    addItem(landlord, "b", "DEDUCT", " ", 50_000, "사유").andExpect(status().isBadRequest());
    addItem(landlord, "c", "DEDUCT", "벽지", 0, "사유").andExpect(status().isBadRequest());
    addItem(landlord, "d", "DEDUCT", "가".repeat(31), 1, "사유").andExpect(status().isBadRequest());

    assertThat(count("state.settlement_item")).isZero();
  }

  @Test
  void 같은_키로_다시_보내면_처음_항목을_돌려준다() throws Exception {
    UUID first = created(addItem(landlord, "same", "DEDUCT", "벽지 손상", 50_000, "사유"));

    addItem(landlord, "same", "DEDUCT", "벽지 손상", 50_000, "사유")
        .andExpect(status().isCreated())
        .andExpect(header().string(SettlementController.REPLAYED, "true"))
        .andExpect(jsonPath("$.id").value(first.toString()));
    assertThat(count("state.settlement_item")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.proposal WHERE settlement_item_id = ?",
                Long.class,
                first))
        .isEqualTo(1);
  }

  @Test
  void 남의_정산이면_NOT_FOUND다() throws Exception {
    addItem(member(), "other", "DEDUCT", "벽지", 1, "사유").andExpect(status().isNotFound());
  }

  private UUID waitingOf(UUID item) {
    return jdbc.queryForObject(
        "SELECT current_proposal_id FROM state.settlement_item WHERE id = ?", UUID.class, item);
  }

  private String itemStatus(UUID item) {
    return jdbc.queryForObject(
        "SELECT status FROM state.settlement_item WHERE id = ?", String.class, item);
  }

  private Optional<RequestStatus> request(UUID item, PartySide requestedBy) {
    return waits.statusOf(
        RequestTarget.of(TargetKind.SETTLEMENT_ITEM, item), RequestKind.PROPOSAL, requestedBy);
  }

  private ResultActions addItem(
      UUID member, String key, String direction, String category, long amount, String reason)
      throws Exception {
    String json =
        "{\"direction\":\""
            + direction
            + "\",\"category\":\""
            + category
            + "\",\"amount\":"
            + amount
            + ",\"reason\":\""
            + reason
            + "\"}";
    return send(post("/api/settlements/{id}/items", settlement), member, key, json);
  }

  private ResultActions exclude(UUID member, UUID item, String key, String reason, UUID seen)
      throws Exception {
    String json =
        "{\"reason\":\""
            + reason
            + "\""
            + (seen == null ? "" : ",\"seenProposalId\":\"" + seen + "\"")
            + "}";
    return send(post("/api/settlement-items/{id}/exclude", item), member, key, json);
  }

  private ResultActions change(
      UUID member, UUID item, String key, String direction, long amount, String reason, UUID seen)
      throws Exception {
    String json =
        "{\"direction\":\""
            + direction
            + "\",\"amount\":"
            + amount
            + ",\"reason\":\""
            + reason
            + "\""
            + (seen == null ? "" : ",\"seenProposalId\":\"" + seen + "\"")
            + "}";
    return send(post("/api/settlement-items/{id}/proposals", item), member, key, json);
  }

  private ResultActions send(
      org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
      UUID member,
      String key,
      String json)
      throws Exception {
    return mvc.perform(
        builder
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json));
  }

  private ResultActions agree(UUID member, UUID proposal, String key) throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/agree", proposal)
            .with(loginAs(member))
            .header("Idempotency-Key", key));
  }

  private ResultActions detail(UUID member) throws Exception {
    return mvc.perform(get("/api/settlements/{id}", settlement).with(loginAs(member)));
  }

  private int snapshotNo() {
    return jdbc.queryForObject(
        "SELECT snapshot_no FROM state.settlement WHERE id = ?", Integer.class, settlement);
  }

  private long count(String table) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE room_record_id = ?", Long.class, room);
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
}
