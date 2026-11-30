package com.chilsuitjo.back.settlement.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.settlement.rule.MoneyLeft.Left;
import com.chilsuitjo.back.settlement.rule.MoneyLeft.Reason;
import com.chilsuitjo.back.settlement.rule.MoneyLeft.Transfer;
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
 * 홈의 돈이 남은 건 C 창구({@link MoneyLeftQuery}, 06 MONEY-5a·5b, #594)를 실제 API로 만든 지불·제안으로 본다. 판단의 세부는
 * {@code MoneyLeftTest}가 순수 함수로 본다. 여기서는 후보 고르기(처리 완료·종료 확인 대기)와 repair·payment·proposal에서 읽은 값이
 * 판단에 제대로 들어가는지를 본다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MoneyLeftQueryTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PaymentFixtures payments;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private MoneyLeftQuery query;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
  }

  @Test
  void 처리_완료이고_미정이면_지불이_없어도_남은_건이다() {
    repairStatus("DONE");

    assertThat(query.read(f.room, f.tenant)).containsExactly(left(Reason.UNDECIDED, null));
    assertThat(query.read(f.room, f.landlord)).containsExactly(left(Reason.UNDECIDED, null));
  }

  @Test
  void 합의_대기면_남은_건이고_제안_금액은_싣지_않는다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    f.proposed(f.landlord, "p1", split(82_000, 0));
    repairStatus("DONE");

    assertThat(query.read(f.room, f.tenant)).containsExactly(left(Reason.WAITING_AGREEMENT, null));
  }

  @Test
  void 이견이면_남은_건이다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.dispute(proposal, f.tenant, "d1", "반반 내요").andExpect(status().isOk());
    repairStatus("DONE");

    assertThat(query.read(f.room, f.landlord)).containsExactly(left(Reason.DISPUTED, null));
  }

  @Test
  void MONEY_5b_집주인_부담인데_세입자가_냈으면_집주인이_줄_금액이_남는다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 65_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(65_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());
    repairStatus("DONE");

    assertThat(query.read(f.room, f.tenant))
        .containsExactly(
            left(Reason.AMOUNT_GAP, new Transfer(PartySide.LANDLORD, PartySide.TENANT, 65_000)));
  }

  @Test
  void 합의한_부담대로_냈으면_남지_않는다() throws Exception {
    payments.confirmed(f.room, f.repair, f.landlord, f.tenant, 65_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(65_000, 0));
    f.agree(proposal, f.tenant, "a1").andExpect(status().isOk());
    repairStatus("DONE");

    assertThat(query.read(f.room, f.tenant)).isEmpty();
  }

  @Test
  void 종료_확인_대기도_후보이고_처리_중은_아니다() {
    // MONEY-5a: "종료 요청됨 · 상대 답 없음"은 보이고, 안 됐어요로 답해 처리 중으로 돌아간 건은 보이지 않는다
    repairStatus("CLOSE_WAIT");
    assertThat(query.read(f.room, f.tenant)).containsExactly(left(Reason.UNDECIDED, null));

    repairStatus("IN_PROGRESS");
    assertThat(query.read(f.room, f.tenant)).isEmpty();

    repairStatus("NOT_STARTED");
    assertThat(query.read(f.room, f.tenant)).isEmpty();
  }

  @Test
  void 호실_당사자가_아니면_NOT_FOUND다() {
    UUID stranger = f.stranger();

    assertThatThrownBy(() -> query.read(f.room, stranger))
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  private Left left(Reason reason, Transfer transfer) {
    return new Left(f.repair, reason, transfer);
  }

  private void repairStatus(String status) {
    // 처리 완료면 누가 끝냈는지가 함께 있어야 한다(V1 CHECK status = DONE ⇔ closed_by)
    jdbc.update(
        "UPDATE state.repair_case SET status = ?, closed_by = ? WHERE id = ?",
        status,
        "DONE".equals(status) ? "BOTH" : null,
        f.repair);
  }
}
