package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "전체 금액이 바뀌었어요" 알림({@code REPAIR_TOTAL_CHANGED})이 지불 [맞아요]와 같은 트랜잭션에 저장되는지 본다. 알림 저장이 실패하면 맞아요와 금액
 * 변경 반영(합의 풀기)이 함께 되돌아가야 한다({@code JpaInAppNotifier}·{@code rebase}의 {@code MANDATORY}, #106).
 *
 * <p>알림 창구를 스파이로 바꿔 컨텍스트가 따로 뜨므로 {@code ProposalRebaseTest}와 나눴다. 그 주제의 알림만 실패시키고 다른 알림은 그대로 둔다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProposalRebaseRollbackTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private PaymentFixtures payments;
  @Autowired private PaymentService paymentService;
  @MockitoSpyBean private InAppNotifier inApp;

  @Test
  void 알림_저장이_실패하면_맞아요와_합의_풀기가_함께_되돌아간다() throws Exception {
    MoneyAgendaFixture f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    long ackBefore = f.actionTypes().stream().filter("RESPOND_AMOUNT"::equals).count();
    failTotalChangedNotice();

    assertThatThrownBy(() -> payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 10_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("알림 저장 실패(테스트)");

    // 합의는 풀리지 않았다
    assertThat(f.caseRow())
        .containsEntry("money_status", "AGREED")
        .containsEntry("agreed_proposal_id", agreed);
    // 맞아요도 남지 않아 확인된 합과 행동이 그대로다(지불 기록은 앞 요청이라 남음)
    assertThat(paymentService.confirmedTotal(f.room, f.repair)).isEqualTo(82_000);
    assertThat(f.actionTypes().stream().filter("RESPOND_AMOUNT"::equals).count())
        .isEqualTo(ackBefore);
    // 먼저 저장된 알림도 없다
    assertThat(f.inAppNotifications())
        .noneMatch(n -> InAppTopic.REPAIR_TOTAL_CHANGED.name().equals(n.get("topic")));
  }

  /**
   * {@code REPAIR_TOTAL_CHANGED}만 저장에 실패하게 한다. 다른 주제는 실제로 저장한다. 스파이 바깥에 트랜잭션 프록시({@code
   * MANDATORY})가 있어서 스텁을 거는 호출도 트랜잭션 안에서 한다.
   */
  private void failTotalChangedNotice() {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(tx ->
            doAnswer(
                    invocation -> {
                      InfoCommand command = invocation.getArgument(0);
                      if (command.topic() == InAppTopic.REPAIR_TOTAL_CHANGED) {
                        throw new IllegalStateException("알림 저장 실패(테스트)");
                      }
                      return invocation.callRealMethod();
                    })
                .when(inApp)
                .notify(any()));
  }
}
