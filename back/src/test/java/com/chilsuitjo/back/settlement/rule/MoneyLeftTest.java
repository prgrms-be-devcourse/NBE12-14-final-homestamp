package com.chilsuitjo.back.settlement.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.settlement.rule.MoneyLeft.Left;
import com.chilsuitjo.back.settlement.rule.MoneyLeft.Reason;
import com.chilsuitjo.back.settlement.rule.MoneyLeft.Transfer;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.ConfirmedPayment;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.RepairMoney;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 홈의 돈이 남은 건 판단(06 MONEY-5a·5b, #369·#594)을 순수 함수로 본다. */
class MoneyLeftTest {

  private static final UUID REPAIR = UUID.randomUUID();

  // ---- MONEY-5a: 미정·합의 대기·이견은 지불이 없어도 남은 건, 금액 없음 ----

  @Test
  void 미정이면_지불_기록이_없어도_남은_건이고_금액은_없다() {
    // 정산 후보(RepairCandidates)는 지불 기록이 없는 미정 건을 올리지 않지만, 홈은 보인다(MONEY-5a)
    RepairMoney repair = money(AgendaStatus.NONE, List.of(), List.of(), false);

    assertThat(RepairCandidates.of(repair)).isEmpty();
    assertThat(MoneyLeft.of(repair)).contains(new Left(REPAIR, Reason.UNDECIDED, null));
  }

  @Test
  void 합의_대기면_남은_건이고_제안_금액을_싣지_않는다() {
    RepairMoney repair =
        money(
            AgendaStatus.PENDING,
            List.of(),
            List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000)),
            true);

    assertThat(MoneyLeft.of(repair)).contains(new Left(REPAIR, Reason.WAITING_AGREEMENT, null));
  }

  @Test
  void 이견이면_남은_건이고_금액은_없다() {
    RepairMoney repair = money(AgendaStatus.DISPUTE, List.of(), List.of(), false);

    assertThat(MoneyLeft.of(repair)).contains(new Left(REPAIR, Reason.DISPUTED, null));
  }

  // ---- MONEY-5b: 합의했어도 부담과 낸 돈이 다르면 남은 건 ----

  @Test
  void 집주인_부담인데_세입자가_냈으면_집주인이_세입자에게_줄_금액이_남는다() {
    // MONEY-5b: 집주인 부담 65,000, 세입자가 업체에 65,000을 냈고 보낸 기록이 없다
    RepairMoney repair =
        money(
            AgendaStatus.AGREED,
            List.of(line(LineKind.LANDLORD, 65_000)),
            List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000)),
            true);

    assertThat(MoneyLeft.of(repair))
        .contains(
            new Left(
                REPAIR,
                Reason.AMOUNT_GAP,
                new Transfer(PartySide.LANDLORD, PartySide.TENANT, 65_000)));
  }

  @Test
  void 세입자_부담인데_집주인이_냈으면_세입자가_집주인에게_줄_금액이_남는다() {
    RepairMoney repair =
        money(
            AgendaStatus.AGREED,
            List.of(line(LineKind.TENANT, 30_000)),
            List.of(paid(PayerKind.LANDLORD, PayeeKind.VENDOR, 30_000)),
            true);

    assertThat(MoneyLeft.of(repair))
        .contains(
            new Left(
                REPAIR,
                Reason.AMOUNT_GAP,
                new Transfer(PartySide.TENANT, PartySide.LANDLORD, 30_000)));
  }

  @Test
  void 보낸_기록이_같이_확인되면_완전히_끝나_빠진다() {
    // MONEY-5b "그 지불이 같이 확인되면 완전히 끝남이 되어 목록에서 빠진다"
    RepairMoney repair =
        money(
            AgendaStatus.AGREED,
            List.of(line(LineKind.LANDLORD, 65_000)),
            List.of(
                paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000),
                paid(PayerKind.LANDLORD, PayeeKind.COUNTERPART, 65_000)),
            true);

    assertThat(MoneyLeft.of(repair)).isEmpty();
  }

  @Test
  void 제3자_몫은_남은_건으로_보지_않는다() {
    // 세입자가 제3자 몫을 대신 냈어도 그 돈은 서비스 밖에서 받는다(03 "완전히 끝남")
    RepairMoney repair =
        money(
            AgendaStatus.AGREED,
            List.of(new MoneyLine(LineKind.THIRD_PARTY, "윗집", 50_000)),
            List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 50_000)),
            true);

    assertThat(MoneyLeft.of(repair)).isEmpty();
  }

  @Test
  void 비용_없음은_남지_않는다() {
    RepairMoney repair = money(AgendaStatus.NO_COST, List.of(), List.of(), false);

    assertThat(MoneyLeft.of(repair)).isEmpty();
  }

  // ---- 부르는 쪽 버그 ----

  @Test
  void 금액은_AMOUNT_GAP일_때만_있다() {
    Transfer transfer = new Transfer(PartySide.LANDLORD, PartySide.TENANT, 1);

    assertThatThrownBy(() -> new Left(REPAIR, Reason.UNDECIDED, transfer))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Left(REPAIR, Reason.AMOUNT_GAP, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 제외_상태는_수리비_나누기에_없다() {
    RepairMoney repair = money(AgendaStatus.EXCLUDED, List.of(), List.of(), false);

    assertThatThrownBy(() -> MoneyLeft.of(repair)).isInstanceOf(IllegalArgumentException.class);
  }

  private static RepairMoney money(
      AgendaStatus status,
      List<MoneyLine> lines,
      List<ConfirmedPayment> payments,
      boolean anyPayment) {
    return new RepairMoney(REPAIR, status, lines, payments, anyPayment);
  }

  private static MoneyLine line(LineKind kind, long amount) {
    return new MoneyLine(kind, null, amount);
  }

  private static ConfirmedPayment paid(PayerKind payer, PayeeKind payee, long amount) {
    return new ConfirmedPayment(payer, payee, amount);
  }
}
