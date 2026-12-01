package com.chilsuitjo.back.settlement.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.Answer;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.common.dto.RespondRequest;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import com.chilsuitjo.back.payment.dto.PayeeRequest;
import com.chilsuitjo.back.payment.dto.PayerRequest;
import com.chilsuitjo.back.payment.dto.PaymentCreateRequest;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.proposal.service.ProposalAwaitingConfirm;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.time.LocalDate;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 06 SET-2a·SET-3a 정산 조회의 수리 건 후보와 세 칸·계산 금액(4-8 {@code GET /api/settlements/{id}}의 {@code
 * candidates}·{@code sheet})을 실제 지불·제안·정산 항목으로 본다. 계산의 세부는 {@code RepairCandidatesTest}·{@code
 * SettlementSheetTest}가 순수 함수로 본다. 여기서는 repair·payment·proposal에서 읽은 값이 조회에 제대로 들어가는지를 본다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettlementSheetApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PaymentFixtures payments;
  @Autowired private PaymentService paymentService;
  @Autowired private RoomAccessService access;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private FakeWaitService waits;
  @Autowired private ProposalAwaitingConfirm proposalPort;

  private MoneyAgendaFixture f;
  private UUID settlement;

  @BeforeEach
  void setUp() throws Exception {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    String body =
        mvc.perform(
                post("/api/rooms/{id}/settlement", f.room)
                    .with(loginAs(f.landlord))
                    .header("Idempotency-Key", "open"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    settlement = UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  @Test
  void SET_2a_집주인_부담을_세입자가_냈으면_집주인에서_세입자로_후보가_오른다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 65_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(65_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());
    repairStatus("DONE");

    for (UUID viewer : List.of(f.tenant, f.landlord)) {
      detail(viewer)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.candidates.length()").value(1))
          .andExpect(jsonPath("$.candidates[0].repairCaseId").value(f.repair.toString()))
          .andExpect(jsonPath("$.candidates[0].direction").value("ADD"))
          .andExpect(jsonPath("$.candidates[0].amount").value(65_000))
          .andExpect(jsonPath("$.sheet.undecidedRepairCaseIds", empty()));
    }
  }

  @Test
  void SET_2a_보낸_기록_65000이_있으면_후보는_0원이라_오르지_않는다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 65_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(65_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());
    // 집주인이 세입자에게 보낸 돈은 기준 금액에 들지 않아 합의가 그대로다
    paidToCounterpart(f.landlord, f.tenant, 65_000);
    repairStatus("DONE");

    detail(f.tenant).andExpect(status().isOk()).andExpect(jsonPath("$.candidates", empty()));
  }

  @Test
  void 돈이_미정이면_지불_기록이_있을_때만_확인_기다림_칸에_오른다() throws Exception {
    repairStatus("DONE");
    detail(f.tenant)
        .andExpect(jsonPath("$.candidates", empty()))
        .andExpect(jsonPath("$.sheet.undecidedRepairCaseIds", empty()));

    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    detail(f.tenant)
        .andExpect(jsonPath("$.candidates", empty()))
        .andExpect(jsonPath("$.sheet.undecidedRepairCaseIds", contains(f.repair.toString())));
  }

  @Test
  void 처리_중으로_멈춘_수리_건의_돈도_후보에_오른다() throws Exception {
    // 거주 종료 뒤에는 수리 상태가 멈춰도 돈 행동은 된다(03 "상태별로 할 수 있는 일"). 홈 돈이 남은 건과 달리 수리 상태로 거르지 않는다
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 65_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(65_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());
    repairStatus("IN_PROGRESS");

    detail(f.tenant)
        .andExpect(jsonPath("$.candidates.length()").value(1))
        .andExpect(jsonPath("$.candidates[0].direction").value("ADD"))
        .andExpect(jsonPath("$.candidates[0].amount").value(65_000));
  }

  @Test
  void 시작_전이어도_지불_기록이_있는_미정_수리_건은_확인_기다림_칸에_오른다() throws Exception {
    repairStatus("NOT_STARTED");
    detail(f.tenant).andExpect(jsonPath("$.sheet.undecidedRepairCaseIds", empty()));

    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    detail(f.tenant)
        .andExpect(jsonPath("$.sheet.undecidedRepairCaseIds", contains(f.repair.toString())));
  }

  @Test
  void 이미_정산_항목으로_넣은_수리_건은_후보에서_빠진다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();

    detail(f.tenant)
        .andExpect(jsonPath("$.candidates", empty()))
        .andExpect(jsonPath("$.sheet.pendingItemIds", contains(item.toString())));
  }

  @Test
  void 후보를_넣으면_서버가_센_금액으로_확인_대기가_되고_상대가_한_번_눌러_합의한다() throws Exception {
    agreedDeposit(10_000_000);
    agreedRepairCandidate();
    UUID item = repairItem();

    detail(f.tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.candidates", empty()))
        .andExpect(jsonPath("$.items[0].id").value(item.toString()))
        .andExpect(jsonPath("$.items[0].source").value("REPAIR"))
        .andExpect(jsonPath("$.items[0].repairCaseId").value(f.repair.toString()))
        .andExpect(jsonPath("$.items[0].status").value("PENDING"))
        .andExpect(jsonPath("$.items[0].waiting.terms.direction").value("ADD"))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(65_000))
        .andExpect(jsonPath("$.items[0].waiting.terms.reason").value("수리 건에서 계산한 금액"))
        .andExpect(jsonPath("$.items[0].waiting.proposedBySide").value("LANDLORD"))
        .andExpect(jsonPath("$.items[0].waiting.availableActions", contains("agree", "dispute")))
        .andExpect(jsonPath("$.sheet.pendingItemIds", contains(item.toString())))
        .andExpect(jsonPath("$.sheet.openAdd").value(65_000));
    Integer actions =
        jdbc.queryForObject(
            "SELECT count(*) FROM record.action WHERE settlement_item_id = ? AND type ="
                + " 'INCLUDE_CANDIDATE'",
            Integer.class,
            item);
    org.assertj.core.api.Assertions.assertThat(actions).isEqualTo(1);

    agree(f.tenant, item, "include-agree");
    detail(f.landlord)
        .andExpect(jsonPath("$.items[0].status").value("AGREED"))
        .andExpect(jsonPath("$.items[0].agreed.amount").value(65_000))
        .andExpect(jsonPath("$.sheet.agreedItemIds", contains(item.toString())))
        .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_065_000));
  }

  @Test
  void 후보_넣기를_같은_키로_다시_보내면_처음_항목으로_답한다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();

    includeCandidate(f.landlord, "include", "{\"repairCaseId\":\"" + f.repair + "\"}")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value(item.toString()));
    Integer rows =
        jdbc.queryForObject(
            "SELECT count(*) FROM state.settlement_item WHERE settlement_id = ?",
            Integer.class,
            settlement);
    org.assertj.core.api.Assertions.assertThat(rows).isEqualTo(1);
  }

  @Test
  void 이미_넣은_수리_건을_다시_넣으면_INVALID_STATE() throws Exception {
    agreedRepairCandidate();
    repairItem();

    includeCandidate(f.tenant, "include-2", "{\"repairCaseId\":\"" + f.repair + "\"}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
  }

  @Test
  void 돈이_정해지지_않은_수리_건은_후보로_넣지_못한다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);

    includeCandidate(f.tenant, "include", "{\"repairCaseId\":\"" + f.repair + "\"}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
  }

  @Test
  void 후보_넣기에_금액이나_방향을_함께_보내면_VALIDATION_FAILED() throws Exception {
    agreedRepairCandidate();

    includeCandidate(
            f.tenant,
            "include",
            "{\"repairCaseId\":\"" + f.repair + "\",\"direction\":\"DEDUCT\",\"amount\":1}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void 수리_건에서_온_항목은_바꾸기가_없고_SOURCE_IS_REPAIR() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();

    detail(f.landlord).andExpect(jsonPath("$.items[0].availableActions", contains("exclude")));
    mvc.perform(
            post("/api/settlement-items/{id}/proposals", item)
                .with(loginAs(f.landlord))
                .header("Idempotency-Key", "change")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"direction\":\"ADD\",\"amount\":50000,\"reason\":\"깎자\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOURCE_IS_REPAIR"));
  }

  @Test
  void SET_2c_수리_건_합의가_새로_정해지면_합의한_항목이_다시_확인_대기가_된다() throws Exception {
    agreedDeposit(10_000_000);
    agreedRepairCandidate();
    UUID item = repairItem();
    agree(f.tenant, item, "include-agree");
    UUID before = agreedOf(item);

    // 합의 뒤 바꾸자는 안: 동의 전까지는 항목도 그대로다(03 I "수리 건에 바꾸자는 안만 있을 때는 그대로")
    UUID change = f.proposed(f.landlord, "p2", split(50_000, 15_000));
    detail(f.tenant).andExpect(jsonPath("$.items[0].status").value("AGREED"));

    f.agree(change, f.tenant, "a2").andExpect(status().isOk());
    for (UUID viewer : List.of(f.tenant, f.landlord)) {
      detail(viewer)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.items[0].status").value("PENDING"))
          .andExpect(jsonPath("$.items[0].agreed").isEmpty())
          .andExpect(jsonPath("$.items[0].waiting.terms.direction").value("ADD"))
          .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(50_000))
          .andExpect(jsonPath("$.items[0].waiting.terms.reason").value("수리 건 금액이 바뀌었어요"))
          // 원인 행동(수리 건 합의에 동의)을 한 측이 낸 안으로 남고, 상대가 한 번 눌러 확인한다
          .andExpect(jsonPath("$.items[0].waiting.proposedBySide").value("TENANT"))
          .andExpect(jsonPath("$.sheet.pendingItemIds", contains(item.toString())))
          .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_000_000))
          .andExpect(jsonPath("$.sheet.openAdd").value(50_000));
    }
    detail(f.landlord)
        .andExpect(jsonPath("$.items[0].waiting.availableActions", contains("agree", "dispute")));
    // 이전 합의는 이력으로 남는다(제안 행), 새 안은 서버 행동 PROPOSE로 기록된다
    org.assertj.core.api.Assertions.assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.proposal WHERE id = ?", Integer.class, before))
        .isEqualTo(1);
    org.assertj.core.api.Assertions.assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE type = 'PROPOSE' AND actor_key ="
                    + " 'server' AND proposal_id = ?",
                Integer.class,
                waitingOf(item)))
        .isEqualTo(1);

    agree(f.landlord, item, "again-agree");
    detail(f.tenant)
        .andExpect(jsonPath("$.items[0].status").value("AGREED"))
        .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_050_000));
  }

  @Test
  void SET_2c_기다리는_항목_안도_새_금액_안으로_바뀐다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();
    UUID first = waitingOf(item);
    RequestTarget target = RequestTarget.of(TargetKind.SETTLEMENT_ITEM, item);
    org.assertj.core.api.Assertions.assertThat(waits.latest(RequestKind.PROPOSAL, target))
        .hasValueSatisfying(r ->
            org.assertj.core.api.Assertions.assertThat(r.requestedBySide())
                .isEqualTo(PartySide.LANDLORD));

    UUID change = f.proposed(f.landlord, "p2", split(50_000, 15_000));
    f.agree(change, f.tenant, "a2").andExpect(status().isOk());

    UUID now = waitingOf(item);
    org.assertj.core.api.Assertions.assertThat(now).isNotEqualTo(first);
    detail(f.landlord)
        .andExpect(jsonPath("$.items[0].status").value("PENDING"))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(50_000));
    // 넣은 측(집주인)의 요청은 금액이 바뀌어 닫히고, 새 안을 낸 측(세입자)의 요청이 새로 기다린다
    org.assertj.core.api.Assertions.assertThat(waits.latest(RequestKind.PROPOSAL, target))
        .hasValueSatisfying(r -> {
          org.assertj.core.api.Assertions.assertThat(r.requestedBySide())
              .isEqualTo(PartySide.TENANT);
          org.assertj.core.api.Assertions.assertThat(r.status()).isEqualTo(RequestStatus.WAITING);
        });
    // 처음 안은 기다리는 안에서 내려가고 이력으로 남는다
    org.assertj.core.api.Assertions.assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.proposal WHERE settlement_item_id = ?",
                Integer.class,
                item))
        .isEqualTo(2);
  }

  @Test
  void SET_2c_보낸_기록으로_오갈_금액이_없어지면_빼자고_다시_묻는다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();
    agree(f.tenant, item, "include-agree");

    // 집주인이 세입자에게 65,000을 보냈고 세입자가 맞아요: 수리 건 합의는 그대로지만 후보는 0원
    paidToCounterpart(f.landlord, f.tenant, 65_000);

    detail(f.landlord)
        .andExpect(jsonPath("$.items[0].status").value("PENDING"))
        .andExpect(jsonPath("$.items[0].waiting.exclude").value(true))
        .andExpect(jsonPath("$.items[0].waiting.terms.reason").value("수리 건에서 오갈 금액이 없어졌어요"))
        .andExpect(jsonPath("$.items[0].waiting.proposedBySide").value("TENANT"));
    agree(f.landlord, item, "exclude-agree");
    detail(f.tenant).andExpect(jsonPath("$.items[0].status").value("EXCLUDED"));
  }

  @Test
  void SET_2c_금액이_그대로인_확인이면_항목은_그대로다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();
    agree(f.tenant, item, "include-agree");
    UUID agreed = agreedOf(item);

    // 0원이 아닌 다른 수리 건 일은 이 항목과 상관없다: 같은 금액으로 다시 합의해도 안은 그대로
    UUID same = f.proposed(f.landlord, "p2", split(65_000, 0));
    f.agree(same, f.tenant, "a2").andExpect(status().isOk());

    detail(f.tenant).andExpect(jsonPath("$.items[0].status").value("AGREED"));
    org.assertj.core.api.Assertions.assertThat(agreedOf(item)).isEqualTo(agreed);
    org.assertj.core.api.Assertions.assertThat(waitingOf(item)).isNull();
  }

  @Test
  void SET_2c_지불이_더_확인돼_수리_건_합의가_풀리면_항목도_금액_미정_확인_대기다() throws Exception {
    agreedDeposit(10_000_000);
    agreedRepairCandidate();
    UUID item = repairItem();
    agree(f.tenant, item, "include-agree");

    // 세입자가 10,000을 더 냈고 집주인이 맞아요: 확인된 합 75,000 ≠ 합의 65,000이라 수리 건 합의가 풀린다(MONEY-3b)
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 10_000);

    for (UUID viewer : List.of(f.tenant, f.landlord)) {
      detail(viewer)
          .andExpect(jsonPath("$.items[0].status").value("PENDING"))
          .andExpect(jsonPath("$.items[0].agreed").isEmpty())
          .andExpect(jsonPath("$.items[0].waiting").isEmpty())
          .andExpect(jsonPath("$.sheet.pendingItemIds", contains(item.toString())))
          .andExpect(jsonPath("$.sheet.agreedItemIds", empty()))
          .andExpect(jsonPath("$.sheet.openAdd").value(0))
          .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_000_000));
    }

    // 수리 건 돈이 다시 정해지면 그 금액으로 묻는다
    UUID again = f.proposed(f.landlord, "p2", split(75_000, 0));
    f.agree(again, f.tenant, "a2").andExpect(status().isOk());
    detail(f.landlord)
        .andExpect(jsonPath("$.items[0].status").value("PENDING"))
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(75_000))
        .andExpect(jsonPath("$.items[0].waiting.proposedBySide").value("TENANT"));
  }

  @Test
  void SET_2c_원인_행동을_한_측이_넣은_측이면_기다리던_안을_바꾸고_요청은_그대로다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();
    UUID first = waitingOf(item);

    // 세입자가 바꾸자고 하고 집주인(항목을 넣은 측)이 동의: 집주인의 기다리던 안을 바꾼다(03 1-2 "바꾸기")
    UUID change = f.proposed(f.tenant, "p2", split(50_000, 15_000));
    f.agree(change, f.landlord, "a2").andExpect(status().isOk());

    UUID now = waitingOf(item);
    org.assertj.core.api.Assertions.assertThat(now).isNotEqualTo(first);
    org.assertj.core.api.Assertions.assertThat(
            jdbc.queryForMap("SELECT replaces_id, round FROM record.proposal WHERE id = ?", now))
        .containsEntry("replaces_id", first)
        .containsEntry("round", 1);
    org.assertj.core.api.Assertions.assertThat(
            waits.latest(RequestKind.PROPOSAL, RequestTarget.of(TargetKind.SETTLEMENT_ITEM, item)))
        .hasValueSatisfying(r -> {
          org.assertj.core.api.Assertions.assertThat(r.requestedBySide())
              .isEqualTo(PartySide.LANDLORD);
          org.assertj.core.api.Assertions.assertThat(r.status()).isEqualTo(RequestStatus.WAITING);
        });
    detail(f.tenant)
        .andExpect(jsonPath("$.items[0].waiting.terms.amount").value(50_000))
        .andExpect(jsonPath("$.items[0].waiting.proposedBySide").value("LANDLORD"));
  }

  @Test
  void SET_2c_상대가_공유를_그만둔_동안_금액이_바뀌면_새_안은_남고_요청은_열리지_않는다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();
    agree(f.tenant, item, "include-agree");
    // 그만두기 전에 집주인이 세입자에게 65,000을 보낸 기록을 남긴다(세입자 확인 전이라 후보는 아직 그대로)
    UUID payment = recordToCounterpart(f.landlord, 65_000);
    f.setParty(PartySide.LANDLORD, "SHARING_STOPPED", f.landlord, true);

    // 남은 세입자가 맞아요: 후보가 0원이 되어 세입자 측 빼기 안이 생기지만, 그만둔 집주인에게는 묻지 않는다(03 B, #471)
    paymentService.respond(
        payment, f.tenant, "to-counterpart-ack", new RespondRequest(Answer.ACK, null, 1));

    UUID waiting = waitingOf(item);
    org.assertj.core.api.Assertions.assertThat(waiting).isNotNull();
    org.assertj.core.api.Assertions.assertThat(
            jdbc.queryForMap(
                "SELECT exclude, proposed_by_side FROM record.proposal WHERE id = ?", waiting))
        .containsEntry("exclude", true)
        .containsEntry("proposed_by_side", "TENANT");
    // 마지막 요청은 넣을 때 연 집주인의 요청(세입자가 동의해 답함) 그대로다. 새 안의 요청은 다시 공유할 때 연다
    org.assertj.core.api.Assertions.assertThat(
            waits.latest(RequestKind.PROPOSAL, RequestTarget.of(TargetKind.SETTLEMENT_ITEM, item)))
        .hasValueSatisfying(r -> {
          org.assertj.core.api.Assertions.assertThat(r.requestedBySide())
              .isEqualTo(PartySide.LANDLORD);
          org.assertj.core.api.Assertions.assertThat(r.status()).isEqualTo(RequestStatus.ANSWERED);
        });
    // 그래서 다시 공유할 때 열 요청 후보다: 새 안을 만든 뒤 연 요청이 없다(#471, 정산 항목 안건)
    org.assertj.core.api.Assertions.assertThat(moneyAwaiting(PartySide.LANDLORD))
        .containsExactly(
            new MoneyAwaiting(
                RequestKind.PROPOSAL,
                RequestTarget.of(TargetKind.SETTLEMENT_ITEM, item),
                PartySide.TENANT));
  }

  @Test
  void SET_2c_상대가_공유를_그만둔_동안_넣은_측의_안을_바꾸면_남은_미확인_요청은_공유_중단으로_닫힌다() throws Exception {
    agreedRepairCandidate();
    UUID item = repairItem();
    UUID first = waitingOf(item);
    RequestTarget target = RequestTarget.of(TargetKind.SETTLEMENT_ITEM, item);
    // 집주인이 넣은 안을 세입자가 보지 않아 미확인이 됐다. 공유를 그만둬도 미확인 요청은 닫히지 않는다(CloseAllScope)
    waits.markUnconfirmed(target, RequestKind.PROPOSAL, PartySide.LANDLORD);
    UUID change = f.proposed(f.tenant, "p2", split(50_000, 15_000));
    f.setParty(PartySide.TENANT, "SHARING_STOPPED", f.tenant, true);

    // 넣은 측(집주인)이 수리 건 안에 동의해 금액이 바뀐다: 기다리던 집주인 안을 바꾼다
    f.agree(change, f.landlord, "a2").andExpect(status().isOk());

    org.assertj.core.api.Assertions.assertThat(
            jdbc.queryForObject(
                "SELECT replaces_id FROM record.proposal WHERE id = ?",
                UUID.class,
                waitingOf(item)))
        .isEqualTo(first);
    // 바꾸기 전 안의 요청은 더 답할 안이 아니라 닫는다(사람의 [바꾸기]와 같음, #471). 바꾼 안은 다시 공유할 때 묻는다
    org.assertj.core.api.Assertions.assertThat(waits.latest(RequestKind.PROPOSAL, target))
        .hasValueSatisfying(r -> {
          org.assertj.core.api.Assertions.assertThat(r.status()).isEqualTo(RequestStatus.CLOSED);
          org.assertj.core.api.Assertions.assertThat(r.closedReason())
              .isEqualTo(ClosedReason.SHARING_STOPPED);
        });
  }

  /** 다시 공유·연결 때 그 측이 받을 제안 요청 후보({@link ProposalAwaitingConfirm}). */
  private List<MoneyAwaiting> moneyAwaiting(PartySide recipient) {
    return new TransactionTemplate(transactionManager)
        .execute(status -> proposalPort.of(f.room, recipient));
  }

  @Test
  void 후보_넣기에_금액만_보내도_종류만_보내도_VALIDATION_FAILED() throws Exception {
    agreedRepairCandidate();

    includeCandidate(f.tenant, "k1", "{\"repairCaseId\":\"" + f.repair + "\",\"amount\":1}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    includeCandidate(f.tenant, "k2", "{\"repairCaseId\":\"" + f.repair + "\",\"category\":\"누수\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void 후보_넣기에_사유를_적으면_그_사유가_첫_안에_남는다() throws Exception {
    agreedRepairCandidate();

    created(
        includeCandidate(
            f.tenant, "k1", "{\"repairCaseId\":\"" + f.repair + "\",\"reason\":\"욕실 누수 수리비\"}"));
    detail(f.landlord)
        .andExpect(jsonPath("$.items[0].waiting.terms.reason").value("욕실 누수 수리비"))
        .andExpect(jsonPath("$.items[0].waiting.proposedBySide").value("TENANT"));
  }

  private UUID agreedOf(UUID item) {
    return jdbc.queryForObject(
        "SELECT agreed_proposal_id FROM state.settlement_item WHERE id = ?", UUID.class, item);
  }

  @Test
  void SET_3a_합의된_항목만_계산하고_확인_대기_금액은_따로_보인다() throws Exception {
    agreedDeposit(10_000_000);
    UUID add = addItem(f.landlord, "i1", "ADD", "관리비 정산", 65_000, "선납분");
    agree(f.tenant, add, "i1-agree");
    UUID deduct = addItem(f.landlord, "i2", "DEDUCT", "청소비", 150_000, "퇴거 청소");

    for (UUID viewer : List.of(f.tenant, f.landlord)) {
      detail(viewer)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_065_000))
          .andExpect(jsonPath("$.sheet.referenceAmount").isEmpty())
          .andExpect(jsonPath("$.sheet.agreedItemIds", contains(add.toString())))
          .andExpect(jsonPath("$.sheet.pendingItemIds", contains(deduct.toString())))
          .andExpect(jsonPath("$.sheet.disputeItemIds", empty()))
          .andExpect(jsonPath("$.sheet.openDeduct").value(150_000))
          .andExpect(jsonPath("$.sheet.openAdd").value(0));
    }
  }

  @Test
  void 이견_항목은_이견_칸이고_마지막_안의_금액이_정해지지_않은_금액이다() throws Exception {
    agreedDeposit(10_000_000);
    UUID deduct = addItem(f.landlord, "i1", "DEDUCT", "청소비", 150_000, "퇴거 청소");
    UUID waiting = waitingOf(deduct);
    mvc.perform(
            post("/api/proposals/{id}/dispute", waiting)
                .with(loginAs(f.tenant))
                .header("Idempotency-Key", "i1-dispute")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"청소는 했어요\"}"))
        .andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_000_000))
        .andExpect(jsonPath("$.sheet.disputeItemIds", contains(deduct.toString())))
        .andExpect(jsonPath("$.sheet.openDeduct").value(150_000));
  }

  @Test
  void 빼기에_동의해_제외된_항목은_어느_칸에도_없고_계산에서_빠진다() throws Exception {
    agreedDeposit(10_000_000);
    UUID deduct = addItem(f.landlord, "i1", "DEDUCT", "청소비", 150_000, "퇴거 청소");
    agree(f.tenant, deduct, "i1-agree");
    created(
        mvc.perform(
            post("/api/settlement-items/{id}/exclude", deduct)
                .with(loginAs(f.tenant))
                .header("Idempotency-Key", "i1-exclude")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"청소는 했어요\"}")));
    agree(f.landlord, deduct, "i1-exclude-agree");

    detail(f.tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].status").value("EXCLUDED"))
        .andExpect(jsonPath("$.sheet.agreedItemIds", empty()))
        .andExpect(jsonPath("$.sheet.pendingItemIds", empty()))
        .andExpect(jsonPath("$.sheet.calculatedAmount").value(10_000_000));
  }

  @Test
  void SET_1a_보증금_확인_전이면_계산_금액은_없고_적힌_보증금으로_참고값을_준다() throws Exception {
    depositProposal(f.landlord, "d1", 10_000_000);
    UUID add = addItem(f.landlord, "i1", "ADD", "관리비 정산", 65_000, "선납분");
    agree(f.tenant, add, "i1-agree");

    detail(f.tenant)
        .andExpect(jsonPath("$.sheet.calculatedAmount").isEmpty())
        .andExpect(jsonPath("$.sheet.referenceAmount").value(10_065_000));
  }

  @Test
  void 보증금을_적지_않았으면_계산_금액도_참고값도_없다() throws Exception {
    detail(f.tenant)
        .andExpect(jsonPath("$.sheet.calculatedAmount").isEmpty())
        .andExpect(jsonPath("$.sheet.referenceAmount").isEmpty())
        .andExpect(jsonPath("$.candidates", empty()));
  }

  private ResultActions detail(UUID member) throws Exception {
    return mvc.perform(get("/api/settlements/{id}", settlement).with(loginAs(member)));
  }

  private void agreedDeposit(long amount) throws Exception {
    UUID proposal = depositProposal(f.landlord, "d1", amount);
    mvc.perform(
            post("/api/proposals/{id}/agree", proposal)
                .with(loginAs(f.tenant))
                .header("Idempotency-Key", "d1-agree"))
        .andExpect(status().isOk());
  }

  private UUID depositProposal(UUID member, String key, long amount) throws Exception {
    return created(
        mvc.perform(
            post("/api/settlements/{id}/deposit-proposals", settlement)
                .with(loginAs(member))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":" + amount + "}")));
  }

  private UUID addItem(
      UUID member, String key, String direction, String category, long amount, String reason)
      throws Exception {
    return created(
        mvc.perform(
            post("/api/settlements/{id}/items", settlement)
                .with(loginAs(member))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"direction":"%s","category":"%s","amount":%d,"reason":"%s"}
                    """
                        .formatted(direction, category, amount, reason))));
  }

  private void agree(UUID member, UUID item, String key) throws Exception {
    mvc.perform(
            post("/api/proposals/{id}/agree", waitingOf(item))
                .with(loginAs(member))
                .header("Idempotency-Key", key))
        .andExpect(status().isOk());
  }

  private UUID waitingOf(UUID item) {
    return jdbc.queryForObject(
        "SELECT current_proposal_id FROM state.settlement_item WHERE id = ?", UUID.class, item);
  }

  /** 한 당사자가 상대 당사자에게 보낸 돈(받는 사람 = 상대 당사자)을 남기고 상대가 맞아요를 누른다. */
  private void paidToCounterpart(UUID payer, UUID receiver, long amount) {
    UUID payment = recordToCounterpart(payer, amount);
    paymentService.respond(
        payment,
        receiver,
        "to-counterpart-ack-" + Uuids.v7(),
        new RespondRequest(Answer.ACK, null, 1));
  }

  /** 한 당사자가 상대 당사자에게 보낸 돈을 남긴다(상대 확인 전). */
  private UUID recordToCounterpart(UUID payer, long amount) {
    RoomAccess recorder = access.require(f.room, payer);
    return paymentService
        .record(
            recorder,
            "to-counterpart",
            f.repair,
            new PaymentCreateRequest(
                new PayerRequest(PayerKind.valueOf(recorder.side().name()), null),
                new PayeeRequest(PayeeKind.COUNTERPART, null),
                amount,
                LocalDate.of(2026, 11, 28),
                null,
                List.of(),
                true))
        .id();
  }

  /** 수리 건 후보 넣기({@code repairCaseId}만 보냄, #513). */
  private UUID repairItem() throws Exception {
    return created(
        includeCandidate(f.landlord, "include", "{\"repairCaseId\":\"" + f.repair + "\"}"));
  }

  private ResultActions includeCandidate(UUID member, String key, String body) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/items", settlement)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  /** 집주인 부담 65,000을 세입자가 업체에 냈고 둘이 합의했다(후보 "집주인 → 세입자 65,000", SET-2a). */
  private void agreedRepairCandidate() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 65_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(65_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());
    repairStatus("DONE");
  }

  private void repairStatus(String status) {
    // 처리 완료면 누가 끝냈는지가 함께 있어야 한다(V1 CHECK status = DONE ⇔ closed_by)
    jdbc.update(
        "UPDATE state.repair_case SET status = ?, closed_by = ? WHERE id = ?",
        status,
        "DONE".equals(status) ? "BOTH" : null,
        f.repair);
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }
}
