package com.chilsuitjo.back.settlement.controller;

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
 * 06 SET-1 보증금 금액 적기·확인(4-8 {@code deposit-proposals}, 답은 {@code /api/proposals/{id}/agree}·{@code
 * dispute})을 보안·pipeline·진짜 돈 안건 장치·PostgreSQL까지 띄워 본다. 응답 요청은 가짜 기다림({@code FakeWaitService})이
 * 받는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettlementDepositApiTest {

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
  void SET_1_보증금을_적으면_확인_전이고_상대에게_확인_요청이_간다() throws Exception {
    UUID proposal = created(deposit(landlord, "d1", 10_000_000));

    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM state.settlement WHERE id = ?", settlement);
    assertThat(row)
        .containsEntry("deposit_status", "PENDING")
        .containsEntry("current_deposit_proposal_id", proposal);
    assertThat(row.get("agreed_deposit_proposal_id")).isNull();
    Map<String, Object> line =
        jdbc.queryForMap("SELECT * FROM record.proposal_line WHERE proposal_id = ?", proposal);
    assertThat(line).containsEntry("line_kind", "DEPOSIT").containsEntry("amount", 10_000_000L);
    assertThat(
            jdbc.queryForObject(
                "SELECT settlement_id FROM record.proposal WHERE id = ?", UUID.class, proposal))
        .isEqualTo(settlement);
    assertThat(request(PartySide.LANDLORD)).contains(RequestStatus.WAITING);
    // 보증금이 적혀 정산이 바뀌었다(불변식 19)
    assertThat(snapshotNo()).isEqualTo(2);

    detail(tenant)
        .andExpect(jsonPath("$.depositStatus").value("PENDING"))
        .andExpect(jsonPath("$.deposit.agreedAmount").doesNotExist())
        .andExpect(jsonPath("$.deposit.waiting.proposalId").value(proposal.toString()))
        .andExpect(jsonPath("$.deposit.waiting.amount").value(10_000_000))
        .andExpect(jsonPath("$.deposit.waiting.proposedBySide").value("LANDLORD"))
        .andExpect(jsonPath("$.deposit.waiting.availableActions[0]").value("agree"))
        .andExpect(jsonPath("$.deposit.waiting.availableActions[1]").value("dispute"))
        // 답 기다리는 금액이 있으면 새로 적지 않는다
        .andExpect(jsonPath("$.availableActions", not(hasItem("deposit-proposals"))));
    // 적은 쪽은 답할 수 없다
    detail(landlord).andExpect(jsonPath("$.deposit.waiting.availableActions.length()").value(0));
  }

  @Test
  void SET_1b_상대가_맞아요를_누르면_둘_다_확인이다() throws Exception {
    UUID proposal = created(deposit(landlord, "d1", 10_000_000));

    agree(tenant, proposal, "ok").andExpect(status().isOk());

    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM state.settlement WHERE id = ?", settlement);
    assertThat(row)
        .containsEntry("deposit_status", "AGREED")
        .containsEntry("agreed_deposit_proposal_id", proposal);
    assertThat(row.get("current_deposit_proposal_id")).isNull();
    assertThat(request(PartySide.LANDLORD)).contains(RequestStatus.ANSWERED);
    assertThat(snapshotNo()).isEqualTo(3);
    detail(landlord)
        .andExpect(jsonPath("$.depositStatus").value("AGREED"))
        .andExpect(jsonPath("$.deposit.agreedAmount").value(10_000_000))
        .andExpect(jsonPath("$.deposit.waiting").doesNotExist())
        .andExpect(jsonPath("$.availableActions", hasItem("deposit-proposals")));
  }

  @Test
  void 적은_쪽은_자기_금액에_맞아요를_누를_수_없다() throws Exception {
    UUID proposal = created(deposit(landlord, "d1", 10_000_000));

    agree(landlord, proposal, "self").andExpect(status().isForbidden());
  }

  @Test
  void SET_1b_아니에요를_누르면_다른_금액을_다시_적는다() throws Exception {
    UUID first = created(deposit(landlord, "d1", 10_000_000));

    dispute(tenant, first, "no", "계약서는 9,000,000이에요").andExpect(status().isOk());
    detail(tenant)
        .andExpect(jsonPath("$.depositStatus").value("DISPUTE"))
        .andExpect(jsonPath("$.deposit.waiting").doesNotExist())
        .andExpect(jsonPath("$.availableActions", hasItem("deposit-proposals")));

    UUID second = created(deposit(tenant, "d2", 9_000_000));
    agree(landlord, second, "ok").andExpect(status().isOk());

    detail(tenant)
        .andExpect(jsonPath("$.depositStatus").value("AGREED"))
        .andExpect(jsonPath("$.deposit.agreedAmount").value(9_000_000));
    assertThat(
            jdbc.queryForObject(
                "SELECT round FROM record.proposal WHERE id = ?", Integer.class, second))
        .isEqualTo(2);
  }

  @Test
  void 확인한_뒤_다시_적으면_상대가_확인할_때까지_확인한_금액이_그대로다() throws Exception {
    UUID first = created(deposit(landlord, "d1", 10_000_000));
    agree(tenant, first, "ok").andExpect(status().isOk());

    UUID change = created(deposit(tenant, "d2", 9_500_000));

    detail(landlord)
        .andExpect(jsonPath("$.depositStatus").value("AGREED"))
        .andExpect(jsonPath("$.deposit.agreedAmount").value(10_000_000))
        .andExpect(jsonPath("$.deposit.waiting.proposalId").value(change.toString()))
        .andExpect(jsonPath("$.deposit.waiting.amount").value(9_500_000));
  }

  @Test
  void 답_기다리는_금액이_있으면_새로_적지_못한다() throws Exception {
    created(deposit(landlord, "d1", 10_000_000));

    deposit(tenant, "d2", 9_000_000).andExpect(status().isConflict());
  }

  /** 보증금은 역제안이 없다: 상대가 적은 금액을 보고 다른 금액을 적으면 거절하고, [아니에요] 뒤 다시 적는다(06 4-8, SET-1b). */
  @Test
  void 상대가_적은_금액을_보고_다른_금액을_적으면_역제안_없이_INVALID_STATE다() throws Exception {
    UUID first = created(deposit(landlord, "d1", 10_000_000));

    postDeposit(tenant, "d2", "{\"amount\":9000000,\"seenProposalId\":\"" + first + "\"}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    detail(tenant).andExpect(jsonPath("$.deposit.waiting.proposalId").value(first.toString()));
  }

  @Test
  void 답_전에_내가_적은_금액을_바꾸면_같은_회차의_새_안이_기다린다() throws Exception {
    UUID first = created(deposit(landlord, "d1", 10_000_000));
    detail(landlord).andExpect(jsonPath("$.availableActions", hasItem("deposit-proposals")));

    UUID replaced =
        created(
            postDeposit(
                landlord, "d2", "{\"amount\":9900000,\"seenProposalId\":\"" + first + "\"}"));

    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM record.proposal WHERE id = ?", replaced);
    assertThat(row).containsEntry("replaces_id", first).containsEntry("round", 1);
    detail(tenant)
        .andExpect(jsonPath("$.depositStatus").value("PENDING"))
        .andExpect(jsonPath("$.deposit.waiting.proposalId").value(replaced.toString()))
        .andExpect(jsonPath("$.deposit.waiting.amount").value(9_900_000));
    assertThat(request(PartySide.LANDLORD)).contains(RequestStatus.WAITING);
  }

  @Test
  void 같은_키로_다시_보내면_처음_안을_돌려준다() throws Exception {
    UUID first = created(deposit(landlord, "same", 10_000_000));

    deposit(landlord, "same", 10_000_000)
        .andExpect(status().isCreated())
        .andExpect(header().string(SettlementController.REPLAYED, "true"))
        .andExpect(jsonPath("$.id").value(first.toString()));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.proposal WHERE settlement_id = ?",
                Long.class,
                settlement))
        .isEqualTo(1);
  }

  @Test
  void 금액이_없거나_1보다_작으면_VALIDATION_FAILED다() throws Exception {
    postDeposit(landlord, "bad1", "{}").andExpect(status().isBadRequest());
    deposit(landlord, "bad2", 0).andExpect(status().isBadRequest());
    assertThat(snapshotNo()).isEqualTo(1);
  }

  @Test
  void 남의_정산이면_NOT_FOUND다() throws Exception {
    deposit(member(), "other", 10_000_000).andExpect(status().isNotFound());
  }

  private Optional<RequestStatus> request(PartySide requestedBy) {
    return waits.statusOf(
        RequestTarget.of(TargetKind.SETTLEMENT, settlement), RequestKind.PROPOSAL, requestedBy);
  }

  private ResultActions deposit(UUID member, String key, long amount) throws Exception {
    return postDeposit(member, key, "{\"amount\":" + amount + "}");
  }

  private ResultActions postDeposit(UUID member, String key, String json) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/deposit-proposals", settlement)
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

  private ResultActions dispute(UUID member, UUID proposal, String key, String reason)
      throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/dispute", proposal)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"" + reason + "\"}"));
  }

  private ResultActions detail(UUID member) throws Exception {
    return mvc.perform(get("/api/settlements/{id}", settlement).with(loginAs(member)));
  }

  private int snapshotNo() {
    return jdbc.queryForObject(
        "SELECT snapshot_no FROM state.settlement WHERE id = ?", Integer.class, settlement);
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
