package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.noCost;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.payment.service.PaymentReader;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.RepairBurdenDetail;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.proposal.service.ProposalService.AgendaAsSeen;
import com.chilsuitjo.back.proposal.service.ProposalService.ConfirmedTotal;
import com.chilsuitjo.back.repair.rule.RepairSight;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공유를 그만둔 뒤 보이는 행동만으로 다시 계산한 부담 상태({@code ProposalService.statusAsSeen}, decisions 2026-11-27)가
 * 바꾸기·철회를 넣어도 지금 head와 같은 답을 내는지 본다. 모든 행동이 보이면 다시 계산한 상태는 head의 {@code money_status}와 같아야 한다(03
 * 6-6 9번 "상태도 그 시각까지로 다시 계산").
 *
 * <p>기대값: 06 MONEY-3b·3e·3f·3g, 03 1-2 "바꾸기"·"철회"·"합의 대기", decisions 2026-11-29. {@code
 * agendaAsSeen}에는 보이는 지불 ACK의 합계도 넘겨, 기준 금액이 바뀔 때 합의와 기다리는 안을 복원하는지 본다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProposalStatusAsSeenTest {

  private static final BiPredicate<PartySide, Instant> ALL = (side, at) -> true;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PaymentFixtures payments;
  @Autowired private PaymentReader paymentReader;
  @Autowired private RoomGateReader gates;
  @Autowired private CounterpartReader parties;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ProposalService proposals;
  @Autowired private ActionRequestContext requestContext;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    confirmTotal(82_000);
  }

  @Test
  void 바꾼_뒤_새_안에_동의하면_다시_계산해도_합의됨이다() throws Exception {
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    UUID second = f.proposed(f.landlord, "p2", seen(split(60_000, 22_000), first));
    f.agree(second, f.tenant, "a1").andExpect(status().isOk());

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.AGREED);
    assertThat(f.caseRow()).containsEntry("money_status", "AGREED");
  }

  @Test
  void 바꾼_뒤에는_다시_계산해도_합의_대기다() throws Exception {
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.proposed(f.landlord, "p2", seen(split(60_000, 22_000), first));

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.PENDING);
  }

  @Test
  void 합의_전_안을_거두면_다시_계산해도_미정이다() throws Exception {
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.withdraw(proposal, f.landlord, "w1").andExpect(status().isOk());

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.NONE);
  }

  @Test
  void 이견_뒤_낸_안을_거두면_다시_계산해도_미정이다() throws Exception {
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.dispute(first, f.tenant, "d1", "달라요").andExpect(status().isOk());
    UUID next = f.proposed(f.tenant, "p2", split(41_000, 41_000));
    f.withdraw(next, f.tenant, "w1").andExpect(status().isOk());

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.NONE);
  }

  @Test
  void 합의_뒤_바꾸자는_안을_거두면_다시_계산해도_합의됨이다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    UUID change = f.proposed(f.tenant, "p2", split(41_000, 41_000));
    f.withdraw(change, f.tenant, "w1").andExpect(status().isOk());

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.AGREED);
  }

  @Test
  void 거둔_뒤_다시_제안하고_동의하면_다시_계산해도_합의됨이다() throws Exception {
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.withdraw(first, f.landlord, "w1").andExpect(status().isOk());
    UUID next = f.proposed(f.tenant, "p2", split(41_000, 41_000));
    f.agree(next, f.landlord, "a1").andExpect(status().isOk());

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.AGREED);
  }

  @Test
  void 철회가_보이지_않는_사람에게는_그_안이_아직_기다리는_중으로_보인다() throws Exception {
    // 공유를 그만둔 시각이 철회 전이면 그 시각까지의 모습(합의 대기)으로 보인다(03 6-6 9번)
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.withdraw(proposal, f.landlord, "w1").andExpect(status().isOk());
    Instant withdrawnAt =
        ((Timestamp) f.actions(proposal, "WITHDRAW").getFirst().get("created_at")).toInstant();

    assertThat(statusAsSeen((side, at) -> at.isBefore(withdrawnAt)))
        .isEqualTo(AgendaStatus.PENDING);
  }

  @Test
  void 금액이_바뀌어_닫힌_안_뒤에_새로_낸_제안도_다시_계산할_수_있다() throws Exception {
    // rebase는 행동이 없어 다시 쌓기에 보이지 않는다. 새 제안(replaces_id 없음)은 기다림이 없던 때에 나왔으니 그 앞에서 기다리는 안을 비운다
    f.proposed(f.landlord, "p1", split(82_000, 0));
    rebase(92_000);
    f.proposed(f.tenant, "p2", split(46_000, 46_000));

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.PENDING);
    assertThat(f.caseRow()).containsEntry("money_status", "PENDING");
  }

  @Test
  void 금액이_바뀌어_닫힌_안_뒤의_새_제안에_동의하면_다시_계산해도_합의됨이다() throws Exception {
    f.proposed(f.landlord, "p1", split(82_000, 0));
    rebase(92_000);
    UUID next = f.proposed(f.tenant, "p2", split(46_000, 46_000));
    f.agree(next, f.landlord, "a1").andExpect(status().isOk());

    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.AGREED);
  }

  @Test
  void 비용_없음_합의를_푼_맞아요가_보이는_측에게만_이전_합의로_보인다() throws Exception {
    MoneyAgendaFixture zero = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    UUID agreed = zero.proposed(zero.landlord, "p1", noCost());
    zero.agree(agreed, zero.tenant, "a1").andExpect(status().isOk());
    UUID payment = payments.confirmed(zero.room, zero.repair, zero.tenant, zero.landlord, 50_000);
    Instant confirmedAt =
        jdbc.queryForObject(
                "SELECT created_at FROM record.action WHERE payment_id = ? AND type = 'RESPOND_AMOUNT'",
                Timestamp.class,
                payment)
            .toInstant();

    assertThat(zero.caseRow()).containsEntry("money_status", "UNDECIDED");
    AgendaAsSeen visible = agendaAsSeen(zero, ALL);
    assertThat(visible.head().status()).isEqualTo(AgendaStatus.NONE);
    assertThat(visible.head().agreedProposalId()).isNull();
    assertThat(visible.previousAgreedId()).isEqualTo(agreed);

    // 세입자가 집주인의 ACK 직전에 공유를 그만둔 시점의 범위.
    AgendaAsSeen hidden =
        agendaAsSeen(zero, (side, at) -> side == PartySide.TENANT || at.isBefore(confirmedAt));
    assertThat(hidden.head().status()).isEqualTo(AgendaStatus.NO_COST);
    assertThat(hidden.head().agreedProposalId()).isEqualTo(agreed);
    assertThat(hidden.previousAgreedId()).isNull();
  }

  @Test
  void 합의가_풀린_뒤_낸_새_안은_이전_합의와_함께_복원된다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    confirmTotal(92_000);
    UUID waiting = f.proposed(f.tenant, "p2", split(46_000, 46_000));

    AgendaAsSeen shown = agendaAsSeen(f, ALL);
    assertThat(shown.head().status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(shown.head().currentProposalId()).isEqualTo(waiting);
    assertThat(shown.head().agreedProposalId()).isNull();
    assertThat(shown.previousAgreedId()).isEqualTo(agreed);
  }

  @Test
  void 기다리는_안만_있을_때_기준_합계가_달라지면_미정으로_복원된다() throws Exception {
    f.proposed(f.landlord, "p1", split(82_000, 0));
    confirmTotal(92_000);

    AgendaAsSeen shown = agendaAsSeen(f, ALL);
    assertThat(shown.head().status()).isEqualTo(AgendaStatus.NONE);
    assertThat(shown.head().currentProposalId()).isNull();
    assertThat(shown.previousAgreedId()).isNull();
  }

  @Test
  void 합의와_바꾸자는_안이_함께_보이고_당사자마다_행동이_다르다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    UUID waiting = f.proposed(f.tenant, "p2", split(41_000, 41_000));

    RepairBurdenDetail tenant = detail(f.tenant);
    assertThat(tenant.agreed().id()).isEqualTo(agreed);
    assertThat(tenant.waiting().id()).isEqualTo(waiting);
    assertThat(tenant.waiting().lines())
        .containsExactly(
            new MoneyLine(LineKind.LANDLORD, null, 41_000),
            new MoneyLine(LineKind.TENANT, null, 41_000));
    assertThat(tenant.availableActions()).containsExactly("proposals", "withdraw");
    assertThat(detail(f.landlord).availableActions()).containsExactly("agree", "dispute");
  }

  @Test
  void 풀린_합의의_이전_줄과_현재_이견의_대상과_사유가_보인다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    confirmTotal(92_000);
    UUID disputed = f.proposed(f.tenant, "p2", split(46_000, 46_000));
    f.dispute(disputed, f.landlord, "d1", "이 금액에는 동의하기 어려워요").andExpect(status().isOk());

    RepairBurdenDetail detail = detail(f.tenant);
    assertThat(detail.status()).isEqualTo(AgendaStatus.DISPUTE);
    assertThat(detail.agreed()).isNull();
    assertThat(detail.previousAgreed().id()).isEqualTo(agreed);
    assertThat(detail.previousAgreed().lines())
        .containsExactly(new MoneyLine(LineKind.LANDLORD, null, 82_000));
    assertThat(detail.dispute().proposal().id()).isEqualTo(disputed);
    assertThat(detail.dispute().reason()).isEqualTo("이 금액에는 동의하기 어려워요");
    assertThat(detail.dispute().at()).isNotNull();
  }

  @Test
  void 중단_뒤_상대의_이견과_새_안이_가려져도_중단_전_제안은_남는다() throws Exception {
    UUID before = f.proposed(f.tenant, "p1", split(82_000, 0));
    f.setParty(PartySide.TENANT, "SHARING_STOPPED", f.tenant, true);
    f.dispute(before, f.landlord, "d1", "중단 뒤 이견").andExpect(status().isOk());

    assertThat(detail(f.tenant).dispute()).isNull();
    assertThat(detail(f.landlord).dispute().reason()).isEqualTo("중단 뒤 이견");

    UUID after = f.proposed(f.landlord, "p2", split(41_000, 41_000));
    RepairBurdenDetail tenant = detail(f.tenant);
    assertThat(tenant.status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(tenant.waiting().id()).isEqualTo(before);
    assertThat(tenant.availableActions()).isEmpty();
    assertThat(detail(f.landlord).waiting().id()).isEqualTo(after);
  }

  @Test
  void 중단_뒤_상대의_동의가_가려지면_그_안은_합의로_보이지_않는다() throws Exception {
    UUID before = f.proposed(f.tenant, "p1", split(82_000, 0));
    f.setParty(PartySide.TENANT, "SHARING_STOPPED", f.tenant, true);
    f.agree(before, f.landlord, "a1").andExpect(status().isOk());

    RepairBurdenDetail tenant = detail(f.tenant);
    assertThat(tenant.agreed()).isNull();
    assertThat(tenant.waiting().id()).isEqualTo(before);
    assertThat(tenant.availableActions()).isEmpty();
    assertThat(detail(f.landlord).agreed().id()).isEqualTo(before);
  }

  @Test
  void 정산이_끝난_호실의_부담안에는_기다리는_안과_버튼이_없다() throws Exception {
    f.proposed(f.tenant, "p1", split(82_000, 0));
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        f.room);

    RepairBurdenDetail detail = detail(f.tenant);
    assertThat(detail.waiting()).isNull();
    assertThat(detail.availableActions()).isEmpty();
  }

  private RepairBurdenDetail detail(UUID memberId) {
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    tx.setReadOnly(true);
    return tx.execute(status -> {
      var gate = gates.read(f.room, Actor.member(memberId));
      var sight = RepairSight.of(parties.read(f.room, gate.side()), gate.side());
      List<ConfirmedTotal> totals =
          sight.asOf() == null ? List.of() : confirmedTotals(f, sight::sees);
      return proposals.repairBurdenDetail(f.repair, gate, sight.asOf(), sight::sees, totals);
    });
  }

  private AgendaAsSeen agendaAsSeen(
      MoneyAgendaFixture fixture, BiPredicate<PartySide, Instant> sees) {
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    tx.setReadOnly(true);
    return tx.execute(status ->
        proposals.agendaAsSeen(
            fixture.room, fixture.agenda(), sees, confirmedTotals(fixture, sees)));
  }

  private List<ConfirmedTotal> confirmedTotals(
      MoneyAgendaFixture fixture, BiPredicate<PartySide, Instant> sees) {
    return paymentReader.confirmedTotalsAsSeen(fixture.room, fixture.repair, sees).stream()
        .map(point -> new ConfirmedTotal(point.roomSeq(), point.total()))
        .toList();
  }

  /** 확인된 합을 바꾸고 원인 행동의 트랜잭션·행동 시각 안에서 rebase를 부른다(리스너가 하는 일, #468 뒤). */
  private void rebase(long newTotal) {
    confirmTotal(newTotal);
    RequestContextTestSupport.within(
        requestContext,
        Instant.parse("2026-11-29T00:00:00Z"),
        () ->
            new TransactionTemplate(transactionManager)
                .execute(tx -> {
                  proposals.rebase(f.room, f.agenda());
                  return null;
                }));
  }

  private AgendaStatus statusAsSeen() {
    return statusAsSeen(ALL);
  }

  private AgendaStatus statusAsSeen(BiPredicate<PartySide, Instant> sees) {
    return new TransactionTemplate(transactionManager)
        .execute(tx -> proposals.statusAsSeen(f.room, f.agenda(), sees));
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
