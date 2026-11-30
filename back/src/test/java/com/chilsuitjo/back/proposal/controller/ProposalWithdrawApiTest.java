package com.chilsuitjo.back.proposal.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 06 MONEY-3g 철회({@code POST /api/proposals/{id}/withdraw})를 보안·pipeline·행동 기록 저장까지 띄워 본다.
 * 제안·동의·이견은 실제 API로 만든다.
 *
 * <p>기대값: 06 3장 MONEY-3g, 06 4-6 {@code /withdraw}(본문 없음, 200 + {@code proposalId}·{@code
 * replayed}, 오류 {@code NOT_CURRENT_PROPOSAL}·{@code NOT_COUNTERPART_SIDE}), 03 1-2 "철회"·"합의 대기", 03
 * E "제안 철회", 05 {@code proposal} ⑤, decisions 2026-11-29.
 *
 * <p>응답 요청은 가짜({@code FakeWaitService})라 상태만 확인하고, 기준 금액은 세입자가 지불을 남기고 집주인이 맞아요를 눌러 만든다({@code
 * PaymentFixtures}).
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProposalWithdrawApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;
  @Autowired private PaymentFixtures payments;
  @Autowired private PlatformTransactionManager transactionManager;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    confirmTotal(82_000);
  }

  @Test
  void MONEY_3g_합의_전_내_안을_거두면_미정이_되고_요청은_거둠으로_닫힌다() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));

    f.withdraw(proposal, f.landlord, "w1")
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(ProposalController.REPLAYED))
        .andExpect(jsonPath("$.proposalId").value(proposal.toString()))
        .andExpect(jsonPath("$.replayed").value(false));

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(f.caseRow().get("agreed_proposal_id")).isNull();
    assertThat(f.actions(proposal, "WITHDRAW"))
        .singleElement()
        .satisfies(a ->
            assertThat(a)
                .containsEntry("actor_member_id", f.landlord)
                .containsEntry("actor_side", "LANDLORD")
                .containsEntry("room_record_id", f.room));
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WITHDRAWN);
    // 제안 행은 B라 그대로 남는다(05 proposal)
    assertThat(f.countProposals()).isEqualTo(1);
  }

  @Test
  void MONEY_3g_미확인이_된_내_안도_거둘_수_있다() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    waits.markUnconfirmed(f.agendaRequest(), RequestKind.PROPOSAL);

    f.withdraw(proposal, f.landlord, "w1").andExpect(status().isOk());

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WITHDRAWN);
  }

  @Test
  void MONEY_3g_합의_뒤_바꾸자는_안을_거두면_합의는_그대로다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(60_000, 22_000));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    UUID change = f.proposed(f.tenant, "p2", split(50_000, 32_000));

    f.withdraw(change, f.tenant, "w1").andExpect(status().isOk());

    assertThat(f.caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed);
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WITHDRAWN);
  }

  @Test
  void 비용_없음으로_합의한_뒤_바꾸자는_안을_거두면_비용_없음_그대로다() throws Exception {
    // 비용 없음은 확인된 합이 0일 때만 낼 수 있어(#508) setUp에서 82,000이 확인된 호실 대신 새 호실을 쓴다. 확인된 지불이 없으면 바꾸자는 안도
    // 비용 없음뿐이다(02 1-C)
    MoneyAgendaFixture early = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    UUID agreed = early.proposed(early.landlord, "p1", MoneyAgendaFixture.noCost());
    early.agree(agreed, early.tenant, "a1").andExpect(status().isOk());
    UUID change = early.proposed(early.tenant, "p2", MoneyAgendaFixture.noCost());

    early.withdraw(change, early.tenant, "w1").andExpect(status().isOk());

    assertThat(early.caseRow())
        .containsEntry("money_status", "NO_COST")
        .containsEntry("agreed_proposal_id", agreed);
    assertThat(early.caseRow().get("current_proposal_id")).isNull();
  }

  @Test
  void 이견_뒤_낸_안을_거두면_이견이_아니라_미정이다() throws Exception {
    // 03 1-2 "철회": 이견 뒤 낸 안을 거둬도 미정이고, 이견과 사유는 이력(행동 기록)에 남는다
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.dispute(first, f.tenant, "d1", "제 잘못이 아니에요").andExpect(status().isOk());
    UUID next = f.proposed(f.tenant, "p2", split(41_000, 41_000));

    f.withdraw(next, f.tenant, "w1").andExpect(status().isOk());

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.actions(first, "DISPUTE_PROPOSAL"))
        .singleElement()
        .satisfies(a -> assertThat(a).containsEntry("reason", "제 잘못이 아니에요"));
  }

  @Test
  void 바꾼_안을_거두면_바꾸기로_이어진_안이_모두_끝나_미정이다() throws Exception {
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    UUID second = f.proposed(f.landlord, "p2", seen(split(60_000, 22_000), first));

    f.withdraw(second, f.landlord, "w1").andExpect(status().isOk());

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
  }

  @Test
  void 바꿔서_밀려난_지난_안은_거둘_수_없다() throws Exception {
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    UUID second = f.proposed(f.landlord, "p2", seen(split(60_000, 22_000), first));

    f.withdraw(first, f.landlord, "w1")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(f.caseRow()).containsEntry("current_proposal_id", second);
    assertThat(f.actions(first, "WITHDRAW")).isEmpty();
  }

  @Test
  void MONEY_3g_상대가_거두려_하면_NOT_COUNTERPART_SIDE() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));

    f.withdraw(proposal, f.tenant, "w1")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_COUNTERPART_SIDE"));

    assertThat(f.caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", proposal);
    assertThat(f.actions(proposal, "WITHDRAW")).isEmpty();
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void 상대가_이미_동의한_안은_거둘_수_없다() throws Exception {
    // 동의가 먼저 저장되면 뒤에 온 철회는 지금 안이 아니다(03 1-3)
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());

    f.withdraw(proposal, f.landlord, "w1")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(f.caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", proposal);
  }

  @Test
  void 거둔_안에는_상대가_늦게_동의할_수_없다() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.withdraw(proposal, f.landlord, "w1").andExpect(status().isOk());

    f.agree(proposal, f.tenant, "a1")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NOT_CURRENT_PROPOSAL"));

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
  }

  @Test
  void 거둔_뒤에는_누구든_새로_제안할_수_있고_회차가_는다() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.withdraw(proposal, f.landlord, "w1").andExpect(status().isOk());

    UUID next = f.proposed(f.tenant, "p2", split(82_000, 0));

    assertThat(f.caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", next);
    assertThat(f.proposalRow(next)).containsEntry("round", 2);
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
  }

  @Test
  void 같은_키로_철회를_다시_보내면_행동을_더_남기지_않고_재요청으로_돌려준다() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.withdraw(proposal, f.landlord, "same").andExpect(status().isOk());

    f.withdraw(proposal, f.landlord, "same")
        .andExpect(status().isOk())
        .andExpect(header().string(ProposalController.REPLAYED, "true"))
        .andExpect(jsonPath("$.proposalId").value(proposal.toString()))
        .andExpect(jsonPath("$.replayed").value(true));

    assertThat(f.actions(proposal, "WITHDRAW")).hasSize(1);
  }

  @Test
  void 없는_제안이나_그_호실_당사자가_아니면_NOT_FOUND() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));

    f.withdraw(UUID.randomUUID(), f.landlord, "w1")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    f.withdraw(proposal, f.stranger(), "w2")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    assertThat(f.caseRow()).containsEntry("current_proposal_id", proposal);
  }

  @Test
  void Idempotency_Key가_없으면_400() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));

    mvc.perform(post("/api/proposals/{id}/withdraw", proposal).with(loginAs(f.landlord)))
        .andExpect(status().isBadRequest());

    assertThat(f.actions(proposal, "WITHDRAW")).isEmpty();
  }

  /** 이 테스트에서 지금까지 확인된 지불의 합. */
  private long confirmedTotal;

  /**
   * 확인된 합을 {@code total}로 올린다. 실제 지불을 남겨 모자란 만큼만 더한다({@code PaymentFixtures}, 세입자가 남기고 집주인이 맞아요).
   * 같으면 지불을 남기지 않는다. 확인된 합은 줄일 수 없다.
   */
  private void confirmTotal(long total) {
    if (total < confirmedTotal) {
      throw new IllegalArgumentException("확인된 합은 줄일 수 없어요: " + confirmedTotal + " → " + total);
    }
    if (total > confirmedTotal) {
      payments.confirmed(f.room, f.repair, f.tenant, f.landlord, total - confirmedTotal);
      confirmedTotal = total;
    }
  }
}
