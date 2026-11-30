package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.noCost;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 바탕 금액이 같이 확인돼 바뀔 때의 {@code ProposalService.rebase}(06 MONEY-3b·3e). 금액이 바뀌는 경우는 실제 지불을 남기고 상대가
 * [맞아요]를 눌러({@code PaymentFixtures}) pipeline이 낸 {@code PaymentAmountConfirmed}를 repair의 {@code
 * PaymentAmountConfirmedListener}가 듣고 부르는 흐름 그대로 본다. 금액이 그대로인 이벤트(날짜만 고친 확인 등)와 API로 만들 수 없는 상태(행으로
 * 넣은 바꾸자는 안)만 원인 행동의 트랜잭션·행동 시각 창구를 열고 {@code rebase}를 직접 부른다({@link #rebaseNow()}).
 *
 * <p>기대값: 06 3장 MONEY-3b·3e, 03 1-2 "합의가 풀리는 유일한 경우"·"합의 대기", 03 E "(자동) 지불 합계 변경"(두 사람에게 알려 줌, 응답
 * 요청 없음), 05 {@code proposal} ④, decisions 2026-11-17(행동으로 남기지 않음)·2026-11-24(금액이 그대로여도
 * 불림)·2026-11-29.
 *
 * <p>앞 상태는 실제 API(제안·동의)로 만든다. 응답 요청은 가짜({@code FakeWaitService})이고 서비스 안 알림은 실제로 저장한다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProposalRebaseTest {

  private static final Instant AT = Instant.parse("2026-11-29T00:00:00Z");

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;
  @Autowired private PaymentFixtures payments;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ProposalService proposals;
  @Autowired private ActionRequestContext requestContext;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    confirmTotal(82_000);
  }

  // ---- 지불 [맞아요]로 금액이 바뀜(리스너 흐름) ----

  @Test
  void MONEY_3b_합의한_금액과_다른_금액이_같이_확인되면_합의가_풀려_미정이_된다() throws Exception {
    UUID agreed = agreedOn(split(82_000, 0));
    int actionsBefore = f.actionTypes().size();

    confirmTotal(92_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("agreed_proposal_id")).isNull();
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    // 이전 합의는 제안 행과 AGREE 행동으로 참고로 남는다(05 ④)
    assertThat(f.proposalRow(agreed)).containsEntry("id", agreed);
    assertThat(f.actions(agreed, "AGREE")).hasSize(1);
    // rebase는 행동으로 남기지 않는다(decisions 2026-11-17): 새 행동은 지불 기록과 맞아요뿐
    List<String> added = f.actionTypes().subList(actionsBefore, f.actionTypes().size());
    assertThat(added).containsExactly("RECORD_PAYMENT", "RESPOND_AMOUNT");
  }

  @Test
  void MONEY_3b_합의가_풀리면_두_사람에게_전체_금액이_바뀌었다고_한_번씩_알려_준다() throws Exception {
    agreedOn(split(82_000, 0));

    confirmTotal(92_000);

    assertNotifiedBothOnce(f);
  }

  @Test
  void MONEY_3b_수리_전에_비용_없음으로_합의한_뒤_지불이_같이_확인되면_합의가_풀려_미정이_된다() throws Exception {
    // 02 1-C: 확인된 지불이 없을 때는 비용 없음만 낼 수 있어 수리 전에 먼저 합의한다(#484 리뷰). setUp의 호실은 이미 82,000이 확인돼 있어 새
    // 호실을 쓴다
    MoneyAgendaFixture early = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    UUID agreed = early.proposed(early.landlord, "p1", noCost());
    early.agree(agreed, early.tenant, "a1").andExpect(status().isOk());
    assertThat(early.caseRow()).containsEntry("money_status", "NO_COST");

    payments.confirmed(early.room, early.repair, early.tenant, early.landlord, 50_000);

    assertThat(early.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(early.caseRow().get("agreed_proposal_id")).isNull();
    // 이전 합의는 참고로 남는다(05 ④)
    assertThat(early.actions(agreed, "AGREE")).hasSize(1);
    assertNotifiedBothOnce(early);
  }

  @Test
  void MONEY_3e_합의_뒤_기다리던_바꾸자는_안은_금액이_바뀌어_닫히고_재통지가_멈춘다() throws Exception {
    agreedOn(split(82_000, 0));
    UUID change = f.proposed(f.tenant, "c1", split(50_000, 32_000));

    confirmTotal(92_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("agreed_proposal_id")).isNull();
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(f.proposalRow(change)).containsEntry("id", change);
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.CLOSED);
    assertThat(waits.closedReasonOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(ClosedReason.AMOUNT_CHANGED);
  }

  @Test
  void MONEY_3e_합의가_풀리고_기다리던_안도_닫혀도_알림은_한_사람에_한_번이다() throws Exception {
    agreedOn(split(82_000, 0));
    f.proposed(f.tenant, "c1", split(50_000, 32_000));

    confirmTotal(92_000);

    assertNotifiedBothOnce(f);
  }

  @Test
  void MONEY_3e_합의_전_기다리던_안도_합이_다르면_닫히고_미정이_된다() throws Exception {
    // 합의 대기이면 기다리는 안이 있다(03 1-2): 합의도 기다리는 안도 없으면 미정
    f.proposed(f.landlord, "p1", split(82_000, 0));

    confirmTotal(92_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.CLOSED);
    assertThat(waits.closedReasonOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(ClosedReason.AMOUNT_CHANGED);
  }

  @Test
  void MONEY_3e_합의_전_기다리던_안만_닫혀도_두_사람에게_알려_준다() throws Exception {
    // 풀린 합의가 없어도 03 E "(자동) 지불 합계 변경" 줄이라 두 사람에게 알린다(#224 PR ② 결정)
    f.proposed(f.landlord, "p1", split(82_000, 0));

    confirmTotal(92_000);

    assertNotifiedBothOnce(f);
  }

  @Test
  void 미확인이_된_기다리던_안도_금액이_바뀌면_닫힌다() throws Exception {
    f.proposed(f.landlord, "p1", split(82_000, 0));
    waits.markUnconfirmed(f.agendaRequest(), RequestKind.PROPOSAL);

    confirmTotal(92_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.CLOSED);
    assertNotifiedBothOnce(f);
  }

  @Test
  void 합의가_풀리면_비용_없음을_기다리는_안도_닫혀_미정이다() throws Exception {
    agreedOn(split(82_000, 0));
    UUID change = f.proposed(f.tenant, "c1", noCost());

    confirmTotal(92_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("agreed_proposal_id")).isNull();
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(f.proposalRow(change)).containsEntry("id", change);
    assertThat(waits.closedReasonOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(ClosedReason.AMOUNT_CHANGED);
    assertNotifiedBothOnce(f);
  }

  @Test
  void 안이_없거나_이견이면_아무것도_바꾸지_않고_알리지도_않는다() throws Exception {
    confirmTotal(92_000);
    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");

    UUID p = f.proposed(f.landlord, "p1", split(92_000, 0));
    f.dispute(p, f.tenant, "d1", "달라요").andExpect(status().isOk());

    confirmTotal(100_000);

    assertThat(f.caseRow()).containsEntry("money_status", "DISPUTE");
    assertThat(totalChanged(f)).isEmpty();
  }

  @Test
  void 풀린_뒤_또_확인돼도_내릴_안이_없으면_다시_알리지_않는다() throws Exception {
    agreedOn(split(82_000, 0));
    confirmTotal(92_000);
    assertNotifiedBothOnce(f);

    confirmTotal(100_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertNotifiedBothOnce(f);
  }

  @Test
  void 금액이_바뀌어_풀린_뒤에는_새_금액으로_누구든_다시_제안한다() throws Exception {
    agreedOn(split(82_000, 0));
    confirmTotal(92_000);

    UUID next = f.proposed(f.tenant, "p2", split(46_000, 46_000));

    assertThat(f.caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", next);
    assertThat(f.proposalRow(next)).containsEntry("round", 2);
  }

  @Test
  void 금액이_바뀌어_닫힌_안은_거두거나_바꿀_수_없다() throws Exception {
    UUID waiting = f.proposed(f.landlord, "p1", split(82_000, 0));
    confirmTotal(92_000);

    f.withdraw(waiting, f.landlord, "w1").andExpect(status().isConflict());
    f.propose(f.landlord, "p2", seen(split(92_000, 0), waiting)).andExpect(status().isConflict());

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
  }

  // ---- 금액이 그대로인 이벤트·행으로 넣은 상태(rebase를 직접 부름) ----

  @Test
  void 합의한_금액과_같은_금액이면_아무것도_바꾸지_않고_알리지도_않는다() throws Exception {
    // PaymentAmountConfirmed는 금액이 그대로여도 늘 나온다(decisions 2026-11-24)
    UUID agreed = agreedOn(split(60_000, 22_000));

    rebaseNow();

    assertThat(f.caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed);
    assertThat(totalChanged(f)).isEmpty();
  }

  @Test
  void 기다리는_안의_합이_그대로면_닫지_않고_요청도_그대로다() throws Exception {
    UUID waiting = f.proposed(f.landlord, "p1", split(82_000, 0));

    rebaseNow();

    assertThat(f.caseRow())
        .containsEntry("money_status", "PENDING")
        .containsEntry("current_proposal_id", waiting);
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
    assertThat(totalChanged(f)).isEmpty();
  }

  @Test
  void 합의_금액은_그대로이고_바꾸자는_안의_합만_다르면_그_안만_닫고_두_사람에게_알려_준다() throws Exception {
    // 합의(82,000)는 새 합과 맞고 기다리는 바꾸자는 안(92,000)만 맞지 않는 경우(05 ④ "맞지 않는 안을 모두 내린다")
    UUID agreed = agreedOn(split(82_000, 0));
    UUID change = insertWaitingChange(agreed, 92_000);

    rebaseNow();

    assertThat(f.caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed);
    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(f.proposalRow(change)).containsEntry("id", change);
    assertThat(waits.closedReasonOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(ClosedReason.AMOUNT_CHANGED);
    assertNotifiedBothOnce(f);
  }

  @Test
  void 확인된_합이_있을_때_낸_비용_없음_합의는_다음_확인_때_금액이_그대로여도_풀린다() throws Exception {
    // 알려진 한계(decisions 2026-11-29): 제안·동의는 비용 없음을 확인된 합과 견주지 않는데(requireSum), rebase는 비용 없음을 확인된
    // 합이 0일 때만 맞다고 본다(fits). setUp에서 82,000이 이미 확인돼 있다
    UUID agreed = agreedOn(noCost());
    assertThat(f.caseRow()).containsEntry("money_status", "NO_COST");

    rebaseNow(); // PaymentAmountConfirmed는 금액이 그대로여도 나온다(decisions 2026-11-24)

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(f.caseRow().get("agreed_proposal_id")).isNull();
    assertThat(f.actions(agreed, "AGREE")).hasSize(1);
    assertNotifiedBothOnce(f);
  }

  // ---- 알림을 받는 사람 ----

  @Test
  void 세입자가_공유를_그만뒀으면_안은_닫되_아무에게도_알리지_않는다() throws Exception {
    // 공유 중단 제한이 살아 있으면 두 사람 모두에게 만들지 않는다(사진 추가 알림과 같은 조건, 03 B)
    UUID agreed = agreedOn(split(82_000, 0));
    insertWaitingChange(agreed, 92_000);
    f.setParty(PartySide.TENANT, "SHARING_STOPPED", f.tenant, true);

    rebaseNow();

    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(waits.closedReasonOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(ClosedReason.AMOUNT_CHANGED);
    assertThat(totalChanged(f)).isEmpty();
  }

  @Test
  void 집주인이_공유를_그만뒀으면_안은_닫되_아무에게도_알리지_않는다() throws Exception {
    UUID agreed = agreedOn(split(82_000, 0));
    insertWaitingChange(agreed, 92_000);
    f.setParty(PartySide.LANDLORD, "SHARING_STOPPED", f.landlord, true);

    rebaseNow();

    assertThat(f.caseRow().get("current_proposal_id")).isNull();
    assertThat(totalChanged(f)).isEmpty();
  }

  @Test
  void 탈퇴한_쪽에는_알리지_않고_남은_사람에게만_알린다() throws Exception {
    UUID agreed = agreedOn(split(82_000, 0));
    insertWaitingChange(agreed, 92_000);
    f.setParty(PartySide.LANDLORD, "WITHDRAWN", f.landlord, false);

    rebaseNow();

    assertThat(totalChanged(f)).extracting(n -> n.get("member_id")).containsExactly(f.tenant);
  }

  @Test
  void 연결_전_자리에는_알리지_않고_연결된_사람에게만_알린다() throws Exception {
    UUID agreed = agreedOn(split(82_000, 0));
    insertWaitingChange(agreed, 92_000);
    f.setParty(PartySide.TENANT, "INVITED", null, false);

    rebaseNow();

    assertThat(totalChanged(f)).extracting(n -> n.get("member_id")).containsExactly(f.landlord);
  }

  // ---- 거절 ----

  @Test
  void 원인_행동의_트랜잭션_없이_부르면_거절하고_head도_요청도_알림도_그대로다() throws Exception {
    // 행동이 아니라 pipeline 잠금을 지나지 않으므로 원인 행동의 트랜잭션 안에서만 받는다(MANDATORY)
    UUID agreed = agreedOn(split(82_000, 0));
    UUID change = insertWaitingChange(agreed, 92_000);

    assertThatThrownBy(() -> proposals.rebase(f.room, f.agenda()))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(f.caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed)
        .containsEntry("current_proposal_id", change);
    assertThat(waits.statusOf(f.agendaRequest(), RequestKind.PROPOSAL))
        .contains(RequestStatus.WAITING);
    assertThat(totalChanged(f)).isEmpty();
  }

  @Test
  void 수리비_부담이_아닌_안건은_아직_받지_않는다() {
    AgendaRef deposit = new AgendaRef(AgendaKind.DEPOSIT, UUID.randomUUID());

    assertThatThrownBy(() ->
            RequestContextTestSupport.within(
                requestContext,
                AT,
                () ->
                    new TransactionTemplate(transactionManager)
                        .execute(tx -> {
                          proposals.rebase(f.room, deposit);
                          return null;
                        })))
        .isInstanceOf(IllegalStateException.class);
  }

  /** 집주인이 낸 안에 세입자가 동의한 상태. */
  private UUID agreedOn(String body) throws Exception {
    UUID proposal = f.proposed(f.landlord, "a-p", body);
    f.agree(proposal, f.tenant, "a-a").andExpect(status().isOk());
    return proposal;
  }

  /**
   * 확인된 합은 그대로 두고 원인 행동의 트랜잭션·행동 시각 안에서 rebase만 부른다. 금액이 그대로인 {@code PaymentAmountConfirmed}(날짜만 고친
   * 확인 등)와 행으로 넣은 상태({@link #insertWaitingChange})에 쓴다. 금액이 바뀌는 경우는 {@link #confirmTotal}이 리스너로
   * 부른다.
   */
  private void rebaseNow() {
    RequestContextTestSupport.within(
        requestContext,
        AT,
        () ->
            new TransactionTemplate(transactionManager)
                .execute(tx -> {
                  proposals.rebase(f.room, f.agenda());
                  return null;
                }));
  }

  /** 그 호실의 "전체 금액이 바뀌었어요" 알림({@code REPAIR_TOTAL_CHANGED}). */
  private static List<Map<String, Object>> totalChanged(MoneyAgendaFixture on) {
    return on.inAppNotifications().stream()
        .filter(n -> "REPAIR_TOTAL_CHANGED".equals(n.get("topic")))
        .toList();
  }

  /** 두 사람에게 한 번씩, 수리 건을 가리키는 알려 줌(응답 요청 없음, 03 E). */
  private static void assertNotifiedBothOnce(MoneyAgendaFixture on) {
    List<Map<String, Object>> rows = totalChanged(on);
    assertThat(rows)
        .extracting(n -> n.get("member_id"))
        .containsExactlyInAnyOrder(on.tenant, on.landlord);
    assertThat(rows)
        .allSatisfy(n ->
            assertThat(n)
                .containsEntry("kind", "INFO")
                .containsEntry("target_kind", "REPAIR_CASE")
                .containsEntry("target_id", on.repair)
                .containsEntry("response_request_id", null));
  }

  /**
   * 합의가 있는 안건에 세입자가 낸 바꾸자는 안을 행으로 넣고 head와 응답 요청을 그 모양으로 둔다. API로는 "합의 금액과 다른 합의 기다리는 안"을 만들 수
   * 없어서(제안할 때 합을 검사함) 이 경우만 행으로 만든다.
   */
  private UUID insertWaitingChange(UUID agreed, long amount) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO record.proposal
          (id, room_record_id, repair_case_id, proposed_by_side, round, created_at)
        VALUES (?, ?, ?, 'TENANT', 2, CURRENT_TIMESTAMP)
        """,
        id,
        f.room,
        f.repair);
    jdbc.update(
        """
        INSERT INTO record.proposal_line
          (id, room_record_id, proposal_id, line_kind, amount, created_at)
        VALUES (?, ?, ?, 'LANDLORD', ?, CURRENT_TIMESTAMP)
        """,
        UUID.randomUUID(),
        f.room,
        id,
        amount);
    jdbc.update(
        "UPDATE state.repair_case SET current_proposal_id = ? WHERE id = ? AND agreed_proposal_id = ?",
        id,
        f.repair,
        agreed);
    waits.open(
        new OpenRequestCommand(f.room, RequestKind.PROPOSAL, f.agendaRequest(), PartySide.TENANT));
    return id;
  }

  /** 이 테스트에서 지금까지 확인된 지불의 합. */
  private long confirmedTotal;

  /**
   * 확인된 합을 {@code total}로 올린다. 실제 지불을 남겨 모자란 만큼만 더한다({@code PaymentFixtures}, 세입자가 남기고 집주인이 맞아요).
   * 맞아요가 낸 {@code PaymentAmountConfirmed}를 리스너가 들어 rebase를 부른다. 같으면 지불을 남기지 않는다. 확인된 합은 줄일 수 없다.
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
