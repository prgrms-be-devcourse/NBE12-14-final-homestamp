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
import org.springframework.transaction.support.TransactionTemplate;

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
  @Autowired private TransactionTemplate transaction;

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
        // 상대 안에 금액 역제안을 할 수 있고 빼기는 할 수 없다.
        .andExpect(jsonPath("$.items[0].availableActions", contains("proposals")))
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
    change(landlord, item, "again", "DEDUCT", 10_000, "다시", null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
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
    // 바꿔도 상대가 답할 요청은 하나로 묶인다(MONEY-3f). 기한을 다시 세는 것은 WaitService 구현의 몫이라 여기서는 보지 않는다
    assertThat(waits.awaiting(room, PartySide.TENANT))
        .filteredOn(r -> r.kind() == RequestKind.PROPOSAL)
        .hasSize(1);
    detail(tenant)
        .andExpect(jsonPath("$.items[0].waiting.terms.direction").value("ADD"))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(10_000));
  }

  @Test
  void SET_2d_합의_뒤_바꾸자는_안에_이견이면_합의는_그대로다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));
    agree(tenant, waitingOf(item), "ok").andExpect(status().isOk());
    UUID changeId = created(change(landlord, item, "c1", "DEDUCT", 40_000, "일부만", null));

    dispute(tenant, changeId, "d1", "전부 찢어졌어요").andExpect(status().isOk());

    assertThat(itemStatus(item)).isEqualTo("AGREED");
    detail(landlord)
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting").doesNotExist())
        .andExpect(jsonPath("$.items[0].last").doesNotExist());
  }

  @Test
  void 합의_없는_첫_안에_이견이면_무엇에_이견인지_마지막_안으로_보인다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 찢어짐"));
    UUID first = waitingOf(item);

    dispute(tenant, first, "d1", "원래 있던 자국").andExpect(status().isOk());

    assertThat(itemStatus(item)).isEqualTo("DISPUTE");
    detail(tenant)
        .andExpect(jsonPath("$.items[0].agreed").doesNotExist())
        .andExpect(jsonPath("$.items[0].waiting").doesNotExist())
        .andExpect(jsonPath("$.items[0].last.proposalId").value(first.toString()))
        .andExpect(jsonPath("$.items[0].last.terms.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].last.terms.reason").value("벽지 찢어짐"))
        .andExpect(jsonPath("$.items[0].last.proposedBySide").value("LANDLORD"));
  }

  @Test
  void 합의_없는_안은_거두지_못하고_빼기_제안으로_무른다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));
    UUID first = waitingOf(item);

    detail(landlord).andExpect(jsonPath("$.items[0].waiting.availableActions").isEmpty());
    withdraw(landlord, first, "w1")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));

    assertThat(waitingOf(item)).isEqualTo(first);
    assertThat(itemStatus(item)).isEqualTo("PENDING");
    // 내 안이 기다리면 빼기 제안이 그 안을 바꾼다
    created(exclude(landlord, item, "ex", "잘못 넣었어요", first));
    detail(tenant).andExpect(jsonPath("$.items[0].waiting.exclude").value(true));
  }

  @Test
  void 합의_뒤_바꾸자는_안은_거둘_수_있고_합의는_그대로다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));
    agree(tenant, waitingOf(item), "ok").andExpect(status().isOk());
    UUID changeId = created(change(landlord, item, "c1", "DEDUCT", 40_000, "일부만", null));

    detail(landlord)
        .andExpect(jsonPath("$.items[0].waiting.availableActions", contains("withdraw")));
    detail(tenant)
        .andExpect(jsonPath("$.items[0].waiting.availableActions", contains("agree", "dispute")));

    withdraw(landlord, changeId, "w1").andExpect(status().isOk());

    assertThat(itemStatus(item)).isEqualTo("AGREED");
    assertThat(waitingOf(item)).isNull();
    detail(tenant)
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting").doesNotExist());
  }

  @Test
  void 상대가_낸_안이_기다리면_빼기를_내지_못한다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));

    // 지금 본 안과 일치해도 상대 안에 대한 빼기 제안은 받지 않는다.
    exclude(tenant, item, "ex", "아니에요", waitingOf(item))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
  }

  /**
   * 상대가 낸 빼기 안에도 금액으로 역제안할 수 있다("빼자"에 "3만 원만 공제하자"). 빼기 안은 상대 안에 낼 수 없지만, 상대의 빼기 안에 금액안으로 답하는 것은 막지
   * 않는다. 지금 합의는 상대가 역제안에 동의할 때까지 그대로다.
   */
  @Test
  void 상대가_낸_빼기_안에_금액으로_역제안하고_동의하면_그_금액으로_합의된다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 찢어짐"));
    agree(tenant, waitingOf(item), "a1").andExpect(status().isOk());
    UUID excluding = created(exclude(tenant, item, "ex", "이미 고쳤어요", null));
    detail(landlord).andExpect(jsonPath("$.items[0].availableActions", contains("proposals")));

    UUID counter =
        created(
            send(
                post("/api/settlement-items/{id}/proposals", item),
                landlord,
                "counter",
                """
                {
                  "direction": "DEDUCT",
                  "amount": 30000,
                  "reason": "일부만 고쳐졌어요",
                  "seenProposalId": "%s",
                  "disputeReason": "빼기보다 일부 공제가 맞아요"
                }
                """
                    .formatted(excluding)));

    assertThat(
            jdbc.queryForMap(
                "SELECT counter_of_id, exclude, round FROM record.proposal WHERE id = ?", counter))
        .containsEntry("counter_of_id", excluding)
        .containsEntry("exclude", false)
        .containsEntry("round", 3);
    detail(tenant)
        .andExpect(jsonPath("$.items[0].status").value("AGREED"))
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting.proposalId").value(counter.toString()))
        .andExpect(jsonPath("$.items[0].waiting.exclude").value(false))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(30_000))
        .andExpect(jsonPath("$.items[0].waiting.disputeReason").value("빼기보다 일부 공제가 맞아요"));

    agree(tenant, counter, "a2").andExpect(status().isOk());

    assertThat(itemStatus(item)).isEqualTo("AGREED");
    detail(landlord).andExpect(jsonPath("$.items[0].agreed.amount").value(30_000));
  }

  @Test
  void 기존_항목에_0원_역제안을_내면_동의할_때_0원_합의로_정산에_남는다() throws Exception {
    UUID deposit =
        created(
            send(
                post("/api/settlements/{id}/deposit-proposals", settlement),
                landlord,
                "deposit",
                "{\"amount\":10000000}"));
    agree(tenant, deposit, "approve-deposit").andExpect(status().isOk());
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지", 50_000, "도배 비용"));
    agree(tenant, waitingOf(item), "approve-item").andExpect(status().isOk());
    UUID previous = created(change(landlord, item, "raise", "DEDUCT", 150_000, "견적 반영", null));

    UUID counter =
        created(
            send(
                post("/api/settlement-items/{id}/proposals", item),
                tenant,
                "counter",
                """
                {
                  "direction": "DEDUCT",
                  "amount": 0,
                  "reason": "공제 없음",
                  "seenProposalId": "%s",
                  "disputeReason": "입주 전부터 있던 하자입니다"
                }
                """
                    .formatted(previous)));
    detail(landlord)
        .andExpect(jsonPath("$.items[0].agreed.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting.proposalId").value(counter.toString()))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(0))
        .andExpect(jsonPath("$.items[0].waiting.disputeReason").value("입주 전부터 있던 하자입니다"))
        .andExpect(jsonPath("$.sheet.calculatedAmount").value(9_950_000));

    UUID revised = created(change(tenant, item, "revise", "DEDUCT", 0, "기존 하자로 공제 없음", counter));
    agree(landlord, revised, "approve-zero").andExpect(status().isOk());

    detail(tenant)
        .andExpect(jsonPath("$.items[0].status").value("AGREED"))
        .andExpect(jsonPath("$.items[0].agreed.amount").value(0))
        .andExpect(jsonPath("$.sheet.agreedItemIds", contains(item.toString())))
        .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_000_000));
  }

  @Test
  void 본_안이_지금_기다리는_안과_다르면_NOT_CURRENT_PROPOSAL이다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));

    change(landlord, item, "c1", "DEDUCT", 40_000, "다시", null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));
  }

  @Test
  void 빼기와_바꾸기에_사유가_없으면_REASON_REQUIRED다() throws Exception {
    UUID item = created(addItem(landlord, "i1", "DEDUCT", "벽지 손상", 50_000, "벽지 손상"));
    UUID first = waitingOf(item);

    exclude(landlord, item, "ex", " ", first)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
    change(landlord, item, "c1", "DEDUCT", 40_000, " ", first)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
    assertThat(waitingOf(item)).isEqualTo(first);
  }

  @Test
  void 수리_건에서_온_항목은_바꾸지_못하고_남의_호실이면_출처를_알리지_않고_NOT_FOUND다() throws Exception {
    UUID item = repairItem();

    change(landlord, item, "c1", "DEDUCT", 40_000, "다시", null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOURCE_IS_REPAIR"));
    change(member(), item, "c2", "DEDUCT", 40_000, "다시", null).andExpect(status().isNotFound());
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
    // 기존 항목의 금액안은 0원도 받지만, 새 항목을 0원으로 넣지는 못한다(decisions 2026-12-01)
    addItem(landlord, "c", "DEDUCT", "벽지", 0, "사유")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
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

  private ResultActions dispute(UUID member, UUID proposal, String key, String reason)
      throws Exception {
    return send(
        post("/api/proposals/{id}/dispute", proposal),
        member,
        key,
        "{\"reason\":\"" + reason + "\"}");
  }

  private ResultActions withdraw(UUID member, UUID proposal, String key) throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/withdraw", proposal)
            .with(loginAs(member))
            .header("Idempotency-Key", key));
  }

  /** 수리 건에서 온 항목(후보 넣기는 #487에서 열리므로 행을 직접 넣는다). 수리 건의 지금 판 FK는 지연 검사라 한 트랜잭션에 넣는다. */
  private UUID repairItem() {
    UUID part = UUID.randomUUID();
    UUID repair = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    UUID item = UUID.randomUUID();
    transaction.executeWithoutResult(status -> {
      jdbc.update(
          "INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order, created_at,"
              + " version) VALUES (?, ?, '욕실', '천장', 0, CURRENT_TIMESTAMP, 0)",
          part,
          room);
      jdbc.update(
          "INSERT INTO state.repair_case (id, room_record_id, current_content_id, status,"
              + " defect_ack, money_status, created_by_side, created_at, version)"
              + " VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT',"
              + " CURRENT_TIMESTAMP, 0)",
          repair,
          room,
          content);
      jdbc.update(
          "INSERT INTO record.repair_content (id, room_record_id, repair_case_id, no,"
              + " room_part_id, title, created_by_side, created_at)"
              + " VALUES (?, ?, ?, 1, ?, '누수', 'TENANT', CURRENT_TIMESTAMP)",
          content,
          room,
          repair,
          part);
      jdbc.update(
          "INSERT INTO state.settlement_item (id, room_record_id, settlement_id, source,"
              + " repair_case_id, category, status, created_at, version)"
              + " VALUES (?, ?, ?, 'REPAIR', ?, '누수', 'PENDING', CURRENT_TIMESTAMP, 0)",
          item,
          room,
          settlement,
          repair);
    });
    return item;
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
