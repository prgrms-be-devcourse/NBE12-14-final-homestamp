package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.service.FakePaymentService;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import java.sql.Timestamp;
import java.time.Instant;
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
 * <p>기대값: 06 MONEY-3f·3g, 03 1-2 "바꾸기"·"철회"·"합의 대기", decisions 2026-11-29. 금액이 바뀌어 풀린 합의(rebase)는
 * 행동이 없어 다시 계산에 보이지 않는 알려진 한계라 여기서 보지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProposalStatusAsSeenTest {

  private static final BiPredicate<PartySide, Instant> ALL = (side, at) -> true;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakePaymentService payments;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ProposalService proposals;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    payments.seedConfirmedTotal(f.room, f.repair, 82_000);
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

  private AgendaStatus statusAsSeen() {
    return statusAsSeen(ALL);
  }

  private AgendaStatus statusAsSeen(BiPredicate<PartySide, Instant> sees) {
    return new TransactionTemplate(transactionManager)
        .execute(tx -> proposals.statusAsSeen(f.room, f.agenda(), sees));
  }
}
