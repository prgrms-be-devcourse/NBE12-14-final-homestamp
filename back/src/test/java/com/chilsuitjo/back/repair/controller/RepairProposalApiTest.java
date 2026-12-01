package com.chilsuitjo.back.repair.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 06 MONEY-3 부담 제안({@code POST /api/repair-cases/{id}/proposals})을 보안·pipeline·진짜 행동 기록
 * 저장(PostgreSQL)까지 띄워 본다. 제안을 SQL로 넣지 않고 API로 만든 뒤 동의까지 이어 본다.
 *
 * <p>기대값: 06 4-0(만드는 행동은 201 + 만든 ID만, 같은 키면 처음과 같은 응답 + {@code Idempotent-Replayed}), 06 4-6
 * {@code proposals} 줄(본 안 {@code seenProposalId}), 03 E 표 "부담 제안"·"바꾸자는 새 제안"·"바꾸기(내 안)", 03 1-3,
 * 06 MONEY-3f·4a, decisions 2026-11-29(본 안이 지금 기다리는 안과 다르면 {@code NOT_CURRENT_PROPOSAL}, 상대 안이면 이견
 * 사유와 함께 역제안).
 *
 * <p>응답 요청은 가짜({@code FakeWaitService})라 상태만 확인하고, 기준 금액은 세입자가 지불을 남기고 집주인이 맞아요를 눌러 만든다({@code
 * PaymentFixtures}). pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairProposalApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;
  @Autowired private PaymentFixtures payments;
  @Autowired private PlatformTransactionManager transactionManager;

  private final ExecutorService pool = Executors.newFixedThreadPool(3);

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID repair;

  @BeforeEach
  void setUp() {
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

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
  }

  @Test
  void 첫_제안을_내면_201과_제안_ID를_받고_합의_대기가_된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);

    MvcResult result =
        propose(landlord, "p1", split(60_000, 22_000))
            .andExpect(status().isCreated())
            .andExpect(header().doesNotExist(RepairController.REPLAYED))
            .andExpect(jsonPath("$.replayed").doesNotExist())
            .andExpect(jsonPath("$.agenda").doesNotExist())
            .andReturn();
    UUID proposal = idOf(result);

    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", proposal);
    assertThat(caseRow().get("agreed_proposal_id")).isNull();
    assertThat(proposalRow(proposal))
        .containsEntry("room_record_id", room)
        .containsEntry("repair_case_id", repair)
        .containsEntry("proposed_by_side", "LANDLORD")
        .containsEntry("round", 1)
        .containsEntry("no_cost", false)
        .containsEntry("exclude", false);
    assertThat(proposalRow(proposal).get("reason")).isNull();
    assertThat(lines(proposal))
        .containsExactlyInAnyOrder(
            Map.of("line_kind", "LANDLORD", "amount", 60_000L),
            Map.of("line_kind", "TENANT", "amount", 22_000L));
    assertThat(action(proposal, "PROPOSE"))
        .containsEntry("actor_member_id", landlord)
        .containsEntry("actor_side", "LANDLORD")
        .containsEntry("room_record_id", room);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void 실제_API로_첫_제안_뒤_상대가_동의하면_합의된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID proposal = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());

    agree(proposal, tenant, "a1").andExpect(status().isOk());

    assertThat(caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", proposal);
    assertThat(caseRow().get("current_proposal_id")).isNull();
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.ANSWERED);
  }

  @Test
  void 비용_없음_제안에_동의하면_비용_없음이_된다() throws Exception {
    UUID proposal =
        idOf(
            propose(tenant, "p1", "{\"lines\":[],\"noCost\":true}")
                .andExpect(status().isCreated())
                .andReturn());
    assertThat(lines(proposal)).isEmpty();
    assertThat(proposalRow(proposal)).containsEntry("no_cost", true);

    agree(proposal, landlord, "a1").andExpect(status().isOk());

    assertThat(caseRow())
        .containsEntry("money_status", "NO_COST")
        .containsEntry("agreed_proposal_id", proposal);
  }

  @Test
  void 같은_키로_다시_보내면_제안과_응답_요청을_더_만들지_않고_처음_ID를_돌려준다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID first =
        idOf(
            propose(landlord, "same", split(60_000, 22_000))
                .andExpect(status().isCreated())
                .andReturn());

    propose(landlord, "same", split(60_000, 22_000))
        .andExpect(status().isCreated())
        .andExpect(header().string(RepairController.REPLAYED, "true"))
        .andExpect(jsonPath("$.id").value(first.toString()));

    assertThat(countProposals()).isEqualTo(1);
    assertThat(lines(first)).hasSize(2);
    assertThat(countActions("PROPOSE")).isEqualTo(1);
    assertThat(caseRow()).containsEntry("current_proposal_id", first);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void MONEY_3a_제안한_금액의_합이_전체_금액과_다르면_SUM_MISMATCH() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);

    propose(landlord, "p1", split(60_000, 20_000))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.code").value("SUM_MISMATCH"));

    assertThat(countProposals()).isZero();
    assertThat(countActions("PROPOSE")).isZero();
    assertThat(caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL)).isEmpty();
  }

  @Test
  void MONEY_3d_합의_뒤_새_제안은_합의를_그대로_두고_바꾸자는_안이_된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID agreed = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    agree(agreed, tenant, "a1").andExpect(status().isOk());

    UUID change =
        idOf(
            propose(landlord, "p2", split(50_000, 32_000))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed)
        .containsEntry("current_proposal_id", change);
    assertThat(proposalRow(change)).containsEntry("round", 2);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void 이견_뒤_새_제안은_합의_대기가_되고_회차가_는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID first = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    dispute(first, tenant, "d1", "영수증이 달라요").andExpect(status().isOk());

    UUID next =
        idOf(propose(tenant, "p2", split(82_000, 0)).andExpect(status().isCreated()).andReturn());

    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", next);
    assertThat(proposalRow(next))
        .containsEntry("round", 2)
        .containsEntry("proposed_by_side", "TENANT");
  }

  @Test
  void 기다리는_안이_있는데_본_안_없이_제안하면_누구든_NOT_CURRENT_PROPOSAL() throws Exception {
    // 06 4-6 proposals: 화면이 본 기다리는 안(seenProposalId)이 지금과 다르면 NOT_CURRENT_PROPOSAL(03 1-3)
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID waiting = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());

    propose(tenant, "p2", split(82_000, 0))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));
    propose(landlord, "p3", split(50_000, 32_000))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(countProposals()).isEqualTo(1);
    assertThat(caseRow()).containsEntry("current_proposal_id", waiting);
  }

  @Test
  void 상대_안을_보고도_역제안_사유가_없으면_REASON_REQUIRED() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID waiting = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());

    propose(tenant, "p2", seen(split(82_000, 0), waiting))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("REASON_REQUIRED"));

    assertThat(countProposals()).isEqualTo(1);
    assertThat(caseRow()).containsEntry("current_proposal_id", waiting);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void MONEY_4a_상대_안에_이견과_다른_안을_내면_새_안이_기다리고_회차가_오른다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID original = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    String body =
        """
        {
          "lines": [{"kind": "LANDLORD", "amount": 82000}],
          "seenProposalId": "%s",
          "disputeReason": "수리비는 집주인 부담이라고 생각해요"
        }
        """
            .formatted(original);

    UUID counter = idOf(propose(tenant, "p2", body).andExpect(status().isCreated()).andReturn());

    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", counter);
    assertThat(proposalRow(counter))
        .containsEntry("counter_of_id", original)
        .containsEntry("round", 2)
        .containsEntry("proposed_by_side", "TENANT");
    assertThat(action(counter, "COUNTER")).containsEntry("reason", "수리비는 집주인 부담이라고 생각해요");
    // 역제안의 이견 사유는 상대가 답할 안과 함께 보인다(03 E "이견 + 역제안")
    mvc.perform(get("/api/repair-cases/{id}", repair).with(loginAs(landlord)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.money.waiting.proposalId").value(counter.toString()))
        .andExpect(jsonPath("$.money.waiting.disputeReason").value("수리비는 집주인 부담이라고 생각해요"));

    propose(tenant, "p2", body)
        .andExpect(status().isCreated())
        .andExpect(header().string(RepairController.REPLAYED, "true"))
        .andExpect(jsonPath("$.id").value(counter.toString()));
    assertThat(countActions("COUNTER")).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   "})
  void 빈_이견_사유는_첫_제안과_내_안_바꾸기에서_생략한_것과_같다(String disputeReason) throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    String proposalBody =
        """
        {"lines":[{"kind":"LANDLORD","amount":%d},{"kind":"TENANT","amount":%d}],"disputeReason":"%s"}
        """;
    UUID first =
        idOf(
            propose(landlord, "p1", proposalBody.formatted(60_000, 22_000, disputeReason))
                .andExpect(status().isCreated())
                .andReturn());

    String changed = seen(proposalBody.formatted(50_000, 32_000, disputeReason).strip(), first);
    UUID second =
        idOf(propose(landlord, "p2", changed).andExpect(status().isCreated()).andReturn());

    agree(second, tenant, "a1").andExpect(status().isOk());
  }

  @Test
  void 기다리는_안이_없는데_본_안을_보내면_NOT_CURRENT_PROPOSAL() throws Exception {
    // 화면이 본 안이 그사이 동의·철회·금액 변경으로 끝났다
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID first = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    agree(first, tenant, "a1").andExpect(status().isOk());

    propose(landlord, "p2", seen(split(50_000, 32_000), first))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(countProposals()).isEqualTo(1);
    assertThat(caseRow()).containsEntry("money_status", "AGREED");
    assertThat(caseRow().get("current_proposal_id")).isNull();
  }

  // ---- [바꾸기]: 기다리는 안이 내 안일 때 그 안을 본 채로 낸 제안(06 MONEY-3f) ----

  @Test
  void MONEY_3f_답하기_전에_내_안을_바꾸면_새_안이_기다리고_회차와_요청은_그대로다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());

    UUID after =
        idOf(
            propose(landlord, "p2", seen(split(60_000, 22_000), before))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(RepairController.REPLAYED))
                .andReturn());

    assertThat(after).isNotEqualTo(before);
    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", after);
    assertThat(caseRow().get("agreed_proposal_id")).isNull();
    assertThat(proposalRow(after))
        .containsEntry("replaces_id", before)
        .containsEntry("proposed_by_side", "LANDLORD")
        .containsEntry("round", 1);
    assertThat(proposalRow(after).get("counter_of_id")).isNull();
    assertThat(lines(after))
        .containsExactlyInAnyOrder(
            Map.of("line_kind", "LANDLORD", "amount", 60_000L),
            Map.of("line_kind", "TENANT", "amount", 22_000L));
    // 이전 안은 B 행이라 그대로 남는다(05 proposal ②)
    assertThat(lines(before)).containsExactly(Map.of("line_kind", "LANDLORD", "amount", 82_000L));
    assertThat(countProposals()).isEqualTo(2);
    assertThat(action(after, "PROPOSE")).containsEntry("actor_side", "LANDLORD");
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void MONEY_3f_미확인이_된_내_안을_바꾸면_같은_요청이_다시_기다림이_된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());
    waits.markUnconfirmed(agendaRequest(), RequestKind.PROPOSAL);

    UUID after =
        idOf(
            propose(landlord, "p2", seen(split(60_000, 22_000), before))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow()).containsEntry("current_proposal_id", after);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void MONEY_3f_합의_뒤_바꾸자는_안을_바꿔도_합의는_그대로다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID agreed = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    agree(agreed, tenant, "a1").andExpect(status().isOk());
    UUID change = idOf(propose(tenant, "p2", split(50_000, 32_000)).andReturn());

    UUID changedAgain =
        idOf(
            propose(tenant, "p3", seen(split(40_000, 42_000), change))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed)
        .containsEntry("current_proposal_id", changedAgain);
    assertThat(proposalRow(changedAgain))
        .containsEntry("replaces_id", change)
        .containsEntry("round", 2);
  }

  @Test
  void MONEY_3f_같은_내용으로_바꿔도_받는다() throws Exception {
    // decisions 2026-11-29: 줄이 이전 안과 같아도 받는다
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());

    UUID after =
        idOf(
            propose(landlord, "p2", seen(split(60_000, 22_000), before))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow()).containsEntry("current_proposal_id", after);
    assertThat(proposalRow(after)).containsEntry("replaces_id", before);
  }

  @Test
  void 확인된_지불이_있으면_줄_안을_비용_없음으로_바꿀_수_없고_기다리는_안은_그대로다() throws Exception {
    // 비용 없음은 돈이 들지 않았다는 안이라 확인된 합이 0일 때만 받는다(#508)
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());

    propose(landlord, "p2", seen("{\"lines\":[],\"noCost\":true}", before))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.code").value("SUM_MISMATCH"));

    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", before);
    assertThat(countProposals()).isEqualTo(1);
  }

  @Test
  void 확인된_지불이_있으면_비용_없음_제안은_SUM_MISMATCH() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);

    propose(tenant, "p1", "{\"lines\":[],\"noCost\":true}")
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.code").value("SUM_MISMATCH"));

    assertThat(countProposals()).isZero();
    assertThat(caseRow()).containsEntry("money_status", "UNDECIDED");
  }

  @Test
  void MONEY_3f_이미_바꾼_지난_안을_보고_또_바꾸면_NOT_CURRENT_PROPOSAL() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID first = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());
    UUID second = idOf(propose(landlord, "p2", seen(split(60_000, 22_000), first)).andReturn());

    propose(landlord, "p3", seen(split(50_000, 32_000), first))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(caseRow()).containsEntry("current_proposal_id", second);
    assertThat(countProposals()).isEqualTo(2);
  }

  @Test
  void MONEY_3f_상대가_먼저_동의했으면_늦게_온_바꾸기는_NOT_CURRENT_PROPOSAL() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID first = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());
    agree(first, tenant, "a1").andExpect(status().isOk());

    propose(landlord, "p2", seen(split(60_000, 22_000), first))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", first);
    assertThat(countProposals()).isEqualTo(1);
  }

  @Test
  @Tag("invariant-02")
  void MONEY_3f_바꾼_뒤_지난_안에_동의하면_NOT_CURRENT_PROPOSAL이고_새_안에_동의해야_합의된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID first = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());
    UUID second = idOf(propose(landlord, "p2", seen(split(60_000, 22_000), first)).andReturn());

    agree(first, tenant, "a1")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));
    agree(second, tenant, "a2").andExpect(status().isOk());

    assertThat(caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", second);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.ANSWERED);
  }

  @Test
  void MONEY_3f_바꾸는_안도_합이_다르면_SUM_MISMATCH이고_기다리는_안은_그대로다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());

    propose(landlord, "p2", seen(split(60_000, 20_000), before))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.code").value("SUM_MISMATCH"));

    assertThat(caseRow()).containsEntry("current_proposal_id", before);
    assertThat(countProposals()).isEqualTo(1);
  }

  @Test
  void MONEY_3f_같은_키로_바꾸기를_다시_보내면_처음_ID를_돌려주고_더_만들지_않는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(landlord, "p1", split(82_000, 0)).andReturn());
    UUID after = idOf(propose(landlord, "same", seen(split(60_000, 22_000), before)).andReturn());

    propose(landlord, "same", seen(split(60_000, 22_000), before))
        .andExpect(status().isCreated())
        .andExpect(header().string(RepairController.REPLAYED, "true"))
        .andExpect(jsonPath("$.id").value(after.toString()));

    assertThat(countProposals()).isEqualTo(2);
    assertThat(countActions("PROPOSE")).isEqualTo(2);
    assertThat(caseRow()).containsEntry("current_proposal_id", after);
  }

  // ---- 연결 전 상대: 제안은 혼자 남고 응답 요청은 없다(03 1-4 "연결 전 상대" ②, 불변식 20) ----

  /**
   * 자리가 비었거나 초대만 한(연결 전) 상대에게는 돈의 확인 요청을 만들지 않는다. 제안은 남고 head도 새 안을 가리킨다(연결 전에도 혼자 제안할 수 있고 요청·문자만
   * 없다). 지불의 금액 확인 요청과 같은 조건이다({@code RepairPaymentApiTest}).
   */
  @ParameterizedTest
  @ValueSource(strings = {"EMPTY", "INVITED"})
  void 상대가_연결된_회원이_아니면_제안은_남고_응답_요청은_열지_않는다(String status) throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    disconnectLandlord(status);

    UUID proposal =
        idOf(
            propose(tenant, "p1", split(60_000, 22_000))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", proposal);
    assertThat(proposalRow(proposal)).containsEntry("proposed_by_side", "TENANT");
    assertThat(action(proposal, "PROPOSE")).containsEntry("actor_side", "TENANT");
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL)).isEmpty();
  }

  @Test
  void MONEY_3f_연결_전_상대에게_낸_안을_바꿔도_응답_요청은_열지_않는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    disconnectLandlord("INVITED");
    UUID before = idOf(propose(tenant, "p1", split(82_000, 0)).andReturn());

    UUID after =
        idOf(
            propose(tenant, "p2", seen(split(60_000, 22_000), before))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow()).containsEntry("current_proposal_id", after);
    assertThat(proposalRow(after)).containsEntry("replaces_id", before).containsEntry("round", 1);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL)).isEmpty();
  }

  @Test
  void MONEY_3g_연결_전_상대에게_낸_안도_철회할_수_있고_요청은_남지_않는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    disconnectLandlord("INVITED");
    UUID proposal = idOf(propose(tenant, "p1", split(60_000, 22_000)).andReturn());

    mvc.perform(
            post("/api/proposals/{id}/withdraw", proposal)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "w1"))
        .andExpect(status().isOk());

    assertThat(caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(caseRow().get("current_proposal_id")).isNull();
    // 제안은 B 행이라 철회해도 지우지 않는다(05 proposal ⑤)
    assertThat(countProposals()).isEqualTo(1);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL)).isEmpty();
  }

  /**
   * 상대가 공유를 그만둔 동안에는 그 사람에게 새 확인 요청을 만들지 않는다(03 B). 상대의 중단은 남은 사람의 행동을 막지 않으므로 제안은 남는다. 지불의 금액 확인
   * 요청과 같은 조건이다(#314 (iii)).
   */
  @Test
  void 상대가_공유를_그만둔_동안_낸_제안은_남고_응답_요청은_열지_않는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    stopLandlordSharing();

    UUID proposal =
        idOf(
            propose(tenant, "p1", split(60_000, 22_000))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", proposal);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL)).isEmpty();
  }

  /**
   * 미확인이 된 내 안을 바꾸면 평소에는 같은 요청이 다시 기다림이 된다(06 MONEY-3f). 상대가 그 뒤 공유를 그만뒀으면 다시 기다리게 하지 않는다: 기한을 새로
   * 걸면 그만둔 사람에게 다시 묻는 것이라서다(03 B, #314 CONS-3 병합 조건 2의 proposal {@code restart}). 미확인 요청은 공유 중단으로
   * 닫히지 않으니(A-6은 기다림만 닫음) 그대로 남는다.
   */
  @Test
  void MONEY_3f_상대가_공유를_그만둔_뒤_미확인_안을_바꾸면_남은_요청은_공유_중단으로_닫힌다() throws Exception {
    // CONS-3 병합 조건 2(#471): 바꾸기 전 안의 요청은 더 답할 안이 아니다. 바뀐 안은 다시 공유할 때 새 요청으로 묻는다
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID before = idOf(propose(tenant, "p1", split(82_000, 0)).andReturn());
    waits.markUnconfirmed(agendaRequest(), RequestKind.PROPOSAL);
    stopLandlordSharing();

    UUID after =
        idOf(
            propose(tenant, "p2", seen(split(60_000, 22_000), before))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow()).containsEntry("current_proposal_id", after);
    assertThat(proposalRow(after)).containsEntry("replaces_id", before);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.CLOSED);
    assertThat(waits.closedReasonOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(ClosedReason.SHARING_STOPPED);
  }

  /**
   * 상대가 공유를 그만둔 뒤 그 사람이 앞서 낸 안에 역제안하면, 이전 요청은 답했으니 "답함"으로 닫히고 그만둔 사람에게 새 요청은 열지 않는다(03 1-4 ②, 03
   * B). 남은 사람의 행동은 막지 않으므로 역제안은 남는다.
   */
  @Test
  void 상대가_공유를_그만둔_뒤_역제안하면_이전_요청은_답함으로_닫히고_새_요청은_열지_않는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID original = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    stopLandlordSharing();

    UUID counter =
        idOf(
            propose(tenant, "p2", countering(split(82_000, 0), original, "집주인 부담이에요"))
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(caseRow()).containsEntry("current_proposal_id", counter);
    assertThat(proposalRow(counter)).containsEntry("counter_of_id", original);
    assertThat(waits.statusOf(agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.ANSWERED);
  }

  @Test
  void 두_측이_동시에_첫_제안을_보내면_먼저_저장된_것만_남고_뒤_것은_409() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    assertThat(
            race(
                () -> propose(landlord, "c1", split(60_000, 22_000)).andReturn(),
                () -> propose(tenant, "c2", split(82_000, 0)).andReturn()))
        .extracting(result -> result.getResponse().getStatus())
        .containsExactlyInAnyOrder(201, 409);
    assertThat(countProposals()).isEqualTo(1);
    assertThat(countActions("PROPOSE")).isEqualTo(1);
    assertThat(caseRow()).containsEntry("money_status", "PENDING");
  }

  @Test
  void 동의와_역제안이_같은_안에_경합하면_성공한_행동만_저장된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID original = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());
    String body =
        """
        {
          "lines": [{"kind": "LANDLORD", "amount": 82000}],
          "seenProposalId": "%s",
          "disputeReason": "전액 집주인 부담으로 제안합니다"
        }
        """
            .formatted(original);

    List<MvcResult> results =
        race(
            () -> agree(original, tenant, "approve").andReturn(),
            () -> propose(tenant, "counter", body).andReturn());
    MvcResult approval = results.getFirst();
    MvcResult counter = results.getLast();
    if (approval.getResponse().getStatus() == 200) {
      assertNotCurrent(counter);
      assertThat(countProposals()).isEqualTo(1);
      assertThat(caseRow())
          .containsEntry("money_status", "AGREED")
          .containsEntry("agreed_proposal_id", original)
          .containsEntry("current_proposal_id", null);
    } else {
      assertNotCurrent(approval);
      assertThat(counter.getResponse().getStatus()).isEqualTo(201);
      assertThat(countProposals()).isEqualTo(2);
      assertThat(caseRow())
          .containsEntry("money_status", "PENDING")
          .containsEntry("current_proposal_id", idOf(counter))
          .containsEntry("agreed_proposal_id", null);
    }
    assertThat(countActions("AGREE") + countActions("COUNTER")).isEqualTo(1);
  }

  @Test
  void 동의와_철회가_같은_안에_경합하면_성공한_행동만_저장된다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);
    UUID original = idOf(propose(landlord, "p1", split(60_000, 22_000)).andReturn());

    List<MvcResult> results =
        race(
            () -> agree(original, tenant, "approve").andReturn(),
            () ->
                mvc.perform(
                        post("/api/proposals/{id}/withdraw", original)
                            .with(loginAs(landlord))
                            .header("Idempotency-Key", "withdraw"))
                    .andReturn());
    MvcResult approval = results.getFirst();
    MvcResult withdrawal = results.getLast();
    if (approval.getResponse().getStatus() == 200) {
      assertNotCurrent(withdrawal);
      assertThat(caseRow())
          .containsEntry("money_status", "AGREED")
          .containsEntry("agreed_proposal_id", original);
    } else {
      assertNotCurrent(approval);
      assertThat(withdrawal.getResponse().getStatus()).isEqualTo(200);
      assertThat(caseRow())
          .containsEntry("money_status", "UNDECIDED")
          .containsEntry("agreed_proposal_id", null);
    }
    assertThat(caseRow().get("current_proposal_id")).isNull();
    assertThat(countActions("AGREE") + countActions("WITHDRAW")).isEqualTo(1);
  }

  @Test
  void 줄_모양이_수리비_부담에_맞지_않으면_VALIDATION_FAILED() throws Exception {
    List<String> bodies =
        List.of(
            "{\"lines\":[],\"noCost\":false}", // 줄 없음
            "{\"noCost\":false}", // 줄 칸 없음
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":82000}],\"noCost\":true}", // 비용 없음 + 줄
            "{\"lines\":[{\"kind\":\"DEDUCT\",\"amount\":82000}]}", // 정산 항목 종류
            "{\"lines\":[{\"amount\":82000}]}", // 종류 없음
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":-1}]}", // 음수
            "{\"lines\":[{\"kind\":\"THIRD_PARTY\",\"amount\":82000}]}", // 제3자 설명 없음
            "{\"lines\":[{\"kind\":\"THIRD_PARTY\",\"thirdPartyLabel\":\" \",\"amount\":82000}]}",
            "{\"lines\":[{\"kind\":\"THIRD_PARTY\",\"thirdPartyLabel\":\""
                + "가".repeat(31)
                + "\",\"amount\":82000}]}", // 제3자 설명 30자 초과
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"thirdPartyLabel\":\"윗집\",\"amount\":82000}]}",
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":82000}],\"reason\":\"그냥\"}", // 수리비 사유
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":9223372036854775807},"
                + "{\"kind\":\"TENANT\",\"amount\":1}]}", // 합이 넘침
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":0}]}", // 합계 0원: 비용 없음으로
            "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":0},"
                + "{\"kind\":\"TENANT\",\"amount\":0}]}"); // 줄이 여럿이어도 합계 0원
    int n = 0;
    for (String body : bodies) {
      propose(landlord, "v" + n++, body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    assertThat(countProposals()).isZero();
    assertThat(countActions("PROPOSE")).isZero();
  }

  @Test
  void 확인된_지불이_없으면_합계_0원_안은_막고_비용_없음으로만_제안한다() throws Exception {
    // 기준 금액 0: 0원 줄 안이 합계 검사를 지나 AGREED(0원 합의)가 되면 NO_COST와 같은 뜻이 둘로 남는다
    propose(landlord, "p1", "{\"lines\":[{\"kind\":\"LANDLORD\",\"amount\":0}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    UUID proposal =
        idOf(
            propose(landlord, "p2", "{\"noCost\":true}")
                .andExpect(status().isCreated())
                .andReturn());
    agree(proposal, tenant, "a1").andExpect(status().isOk());

    assertThat(caseRow()).containsEntry("money_status", "NO_COST");
    assertThat(countProposals()).isEqualTo(1);
  }

  @Test
  void 한쪽이_0원인_나눈_안은_받는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);

    // 프론트 [나눠서]는 세입자 0원 줄도 함께 보낸다(repair-discussions.tsx lines)
    UUID proposal =
        idOf(
            propose(
                    landlord,
                    "p1",
                    "{\"lines\":[{\"kind\":\"TENANT\",\"amount\":0},"
                        + "{\"kind\":\"LANDLORD\",\"amount\":82000}]}")
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(lines(proposal))
        .containsExactlyInAnyOrder(
            Map.of("line_kind", "TENANT", "amount", 0L),
            Map.of("line_kind", "LANDLORD", "amount", 82_000L));
  }

  @Test
  void 빈_사유는_없는_것으로_보고_제3자_줄을_받는다() throws Exception {
    payments.confirmed(room, repair, tenant, landlord, 82_000);

    UUID proposal =
        idOf(
            propose(
                    tenant,
                    "p1",
                    "{\"lines\":[{\"kind\":\"THIRD_PARTY\",\"thirdPartyLabel\":\"윗집\","
                        + "\"amount\":50000},{\"kind\":\"LANDLORD\",\"amount\":32000}],"
                        + "\"reason\":\"\"}")
                .andExpect(status().isCreated())
                .andReturn());

    assertThat(proposalRow(proposal).get("reason")).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT third_party_label FROM record.proposal_line"
                    + " WHERE proposal_id = ? AND line_kind = 'THIRD_PARTY'",
                String.class,
                proposal))
        .isEqualTo("윗집");
  }

  @Test
  void 제3자_설명에_주민번호_형태가_있으면_RESIDENT_ID_BLOCKED() throws Exception {
    propose(
            landlord,
            "p1",
            "{\"lines\":[{\"kind\":\"THIRD_PARTY\",\"thirdPartyLabel\":\"900101-1234567\","
                + "\"amount\":82000}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("RESIDENT_ID_BLOCKED"));

    assertThat(countProposals()).isZero();
  }

  @Test
  void 없는_수리_건이나_그_호실_당사자가_아니면_NOT_FOUND() throws Exception {
    mvc.perform(
            post("/api/repair-cases/{id}/proposals", UUID.randomUUID())
                .with(loginAs(landlord))
                .header("Idempotency-Key", "p1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(split(82_000, 0)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    propose(member(), "p2", split(82_000, 0))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    assertThat(countProposals()).isZero();
  }

  @Test
  void Idempotency_Key가_없으면_400() throws Exception {
    mvc.perform(
            post("/api/repair-cases/{id}/proposals", repair)
                .with(loginAs(landlord))
                .contentType(MediaType.APPLICATION_JSON)
                .content(split(82_000, 0)))
        .andExpect(status().isBadRequest());

    assertThat(countProposals()).isZero();
  }

  private ResultActions propose(UUID memberId, String key, String body) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/proposals", repair)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions agree(UUID proposal, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/agree", proposal)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key));
  }

  private ResultActions dispute(UUID proposal, UUID memberId, String key, String reason)
      throws Exception {
    return mvc.perform(
        post("/api/proposals/{id}/dispute", proposal)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"" + reason + "\"}"));
  }

  /** 본문에 화면이 본 기다리는 안({@code seenProposalId}, 06 4-6)을 더한다. */
  private static String seen(String body, UUID seenProposalId) {
    return body.substring(0, body.length() - 1) + ",\"seenProposalId\":\"" + seenProposalId + "\"}";
  }

  /** 상대 안({@code seenProposalId})에 이견 사유({@code disputeReason})를 달아 내는 역제안(06 MONEY-4a). */
  private static String countering(String body, UUID seenProposalId, String disputeReason) {
    String withSeen = seen(body, seenProposalId);
    return withSeen.substring(0, withSeen.length() - 1)
        + ",\"disputeReason\":\""
        + disputeReason
        + "\"}";
  }

  /** 집주인·세입자 줄로 나눈 안. 0원 줄은 넣지 않는다. */
  private static String split(long landlordAmount, long tenantAmount) {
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

  private static UUID idOf(MvcResult result) throws Exception {
    return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
  }

  private static void assertNotCurrent(MvcResult result) throws Exception {
    assertThat(result.getResponse().getStatus()).isEqualTo(409);
    String code = JsonPath.read(result.getResponse().getContentAsString(), "$.code");
    assertThat(code).isEqualTo("NOT_CURRENT_PROPOSAL");
  }

  private List<MvcResult> race(Callable<MvcResult> first, Callable<MvcResult> second)
      throws Exception {
    CountDownLatch release = holdRoomLock();
    Future<MvcResult> firstResult = pool.submit(first);
    Future<MvcResult> secondResult = pool.submit(second);
    try {
      awaitLockWaiters(2);
    } finally {
      release.countDown();
    }
    return List.of(firstResult.get(10, TimeUnit.SECONDS), secondResult.get(10, TimeUnit.SECONDS));
  }

  /** 다른 트랜잭션에서 호실 행을 잠가 둔다. 돌려준 래치를 내리면 커밋해 잠금을 푼다. */
  private CountDownLatch holdRoomLock() {
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    pool.submit(() ->
        new TransactionTemplate(transactionManager)
            .executeWithoutResult(tx -> {
              jdbc.queryForList("SELECT id FROM state.room_record WHERE id = ? FOR UPDATE", room);
              locked.countDown();
              await(release);
            }));
    await(locked);
    return release;
  }

  private void awaitLockWaiters(int count) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class)
        < count) {
      if (System.nanoTime() > deadline) {
        throw new IllegalStateException("두 요청이 잠금 대기에 들어가지 않았다");
      }
      Thread.sleep(10);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("기다리다 시간이 지났다");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /**
   * 집주인 자리를 연결 전으로 되돌린다({@code EMPTY} 자리 없음처럼, {@code INVITED} 초대만 함). 기준 금액은 연결된 상대가 맞아요를 눌러야
   * 만들어지므로 그 뒤에 부른다.
   */
  private void disconnectLandlord(String status) {
    jdbc.update(
        "UPDATE state.party SET status = ?, member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        status,
        room);
  }

  /** 집주인이 지금 공유를 그만둔 것으로 둔다(연결된 회원 그대로, 03 B). */
  private void stopLandlordSharing() {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
  }

  private RequestTarget agendaRequest() {
    return RequestTarget.of(TargetKind.REPAIR_CASE, repair);
  }

  private Map<String, Object> caseRow() {
    return jdbc.queryForMap("SELECT * FROM state.repair_case WHERE id = ?", repair);
  }

  private Map<String, Object> proposalRow(UUID proposal) {
    return jdbc.queryForMap("SELECT * FROM record.proposal WHERE id = ?", proposal);
  }

  private List<Map<String, Object>> lines(UUID proposal) {
    return jdbc.queryForList(
        "SELECT line_kind, amount FROM record.proposal_line WHERE proposal_id = ?", proposal);
  }

  private long countProposals() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.proposal WHERE repair_case_id = ?", Long.class, repair);
  }

  private Map<String, Object> action(UUID proposal, String type) {
    return jdbc.queryForMap(
        "SELECT * FROM record.action WHERE proposal_id = ? AND type = ?", proposal, type);
  }

  private long countActions(String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = ?",
        Long.class,
        room,
        type);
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
