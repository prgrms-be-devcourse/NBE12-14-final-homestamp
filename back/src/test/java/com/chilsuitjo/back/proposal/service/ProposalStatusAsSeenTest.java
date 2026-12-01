package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.noCost;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.service.PaymentDetailReader;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.proposal.dto.AgendaHead;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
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
 * 공유를 그만둔 뒤 보이는 제안 행동과 지불 [맞아요]로 다시 계산한 부담 상태({@code ProposalService.headAsSeen}, decisions
 * 2026-11-27·2026-11-30)가 바꾸기·철회·금액 변경을 넣어도 지금 head와 같은 답을 내는지 본다. 모든 행동이 보이면 다시 계산한 상태는 head의
 * {@code money_status}와 같아야 한다(03 6-6 9번 "상태도 그 시각까지로 다시 계산").
 *
 * <p>기대값: 06 MONEY-3b·3e·3f·3g, 03 1-2 "바꾸기"·"철회"·"합의 대기", decisions 2026-11-29. [맞아요] 지점은 실제와 같이
 * {@code PaymentDetailReader.confirmedTotalsAsSeen}으로 읽어 넘긴다.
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
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ProposalService proposals;
  @Autowired private ActionRequestContext requestContext;
  @Autowired private PaymentDetailReader paymentDetails;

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
  void 합의_뒤_역제안을_다시_계산하면_기존_합의와_기다리는_역제안이_함께_보인다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "approve").andExpect(status().isOk());
    UUID change = f.proposed(f.tenant, "p2", split(41_000, 41_000));
    UUID counter =
        f.proposed(
            f.landlord,
            "p3",
            """
            {
              "lines": [{"kind": "LANDLORD", "amount": 60000}, {"kind": "TENANT", "amount": 22000}],
              "seenProposalId": "%s",
              "disputeReason": "비율을 다시 제안합니다"
            }
            """
                .formatted(change));

    AgendaHead visible = headAsSeen(f, ALL);
    assertThat(visible.status()).isEqualTo(AgendaStatus.AGREED);
    assertThat(visible.agreedProposalId()).isEqualTo(agreed);
    assertThat(visible.currentProposalId()).isEqualTo(counter);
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
    // 확인된 지불이 없을 때 비용 없음으로 합의하고(02 1-C) 뒤에 지불이 같이 확인돼 합의가 풀린 경우(MONEY-3b)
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

    AgendaHead visible = headAsSeen(zero, ALL);
    assertThat(visible.status()).isEqualTo(AgendaStatus.NONE);
    assertThat(visible.agreedProposalId()).isNull();
    assertThat(visible.previousAgreedProposalId()).isEqualTo(agreed);

    // 세입자가 집주인의 맞아요 직전에 공유를 그만둔 범위: 그 맞아요가 보이지 않아 합의가 그대로다
    AgendaHead hidden =
        headAsSeen(zero, (side, at) -> side == PartySide.TENANT || at.isBefore(confirmedAt));
    assertThat(hidden.status()).isEqualTo(AgendaStatus.NO_COST);
    assertThat(hidden.agreedProposalId()).isEqualTo(agreed);
    assertThat(hidden.previousAgreedProposalId()).isNull();
  }

  @Test
  void 합의가_풀린_뒤_낸_새_안은_이전_합의와_함께_다시_계산된다() throws Exception {
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    confirmTotal(92_000);
    UUID waiting = f.proposed(f.tenant, "p2", split(46_000, 46_000));

    AgendaHead shown = headAsSeen(f, ALL);
    assertThat(shown.status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(shown.currentProposalId()).isEqualTo(waiting);
    assertThat(shown.agreedProposalId()).isNull();
    assertThat(shown.previousAgreedProposalId()).isEqualTo(agreed);
  }

  @Test
  void 기다리는_안만_있을_때_기준_금액이_바뀌면_다시_계산해도_미정이다() throws Exception {
    // 뒤에 새 제안이 없어도 맞아요 지점에서 닫힌다(옛 다시 계산은 합의 대기로 보였음, #484 리뷰 한계)
    f.proposed(f.landlord, "p1", split(82_000, 0));
    confirmTotal(92_000);

    AgendaHead shown = headAsSeen(f, ALL);
    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(shown.status()).isEqualTo(AgendaStatus.NONE);
    assertThat(shown.currentProposalId()).isNull();
    assertThat(shown.previousAgreedProposalId()).isNull();
  }

  @Test
  void 합의가_풀리면_새_합의가_생길_때까지_다시_계산해도_미정이다() throws Exception {
    // 옛 다시 계산은 풀린 합의를 되살리지 못해 합의로 보였다(decisions 2026-11-29 한계)
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    confirmTotal(92_000);

    assertThat(f.caseRow()).containsEntry("money_status", "UNDECIDED");
    assertThat(statusAsSeen()).isEqualTo(AgendaStatus.NONE);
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
    return headAsSeen(f, sees).status();
  }

  /** 상세·목록처럼 같은 범위의 [맞아요] 지점을 payment에서 읽어 다시 계산한다. */
  private AgendaHead headAsSeen(MoneyAgendaFixture fixture, BiPredicate<PartySide, Instant> sees) {
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    tx.setReadOnly(true);
    return tx.execute(status -> {
      List<ProposalService.ConfirmedTotal> totals =
          paymentDetails.confirmedTotalsAsSeen(fixture.room, fixture.repair, sees).stream()
              .map(point -> new ProposalService.ConfirmedTotal(point.roomSeq(), point.total()))
              .toList();
      return proposals.headAsSeen(fixture.room, fixture.agenda(), sees, totals);
    });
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
