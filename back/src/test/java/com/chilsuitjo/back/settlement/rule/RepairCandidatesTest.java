package com.chilsuitjo.back.settlement.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Amount;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.ConfirmedPayment;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.RepairMoney;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Undecided;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 수리 건 후보 계산(03 I "후보 계산", 06 SET-2a)을 순수 함수로 본다. */
class RepairCandidatesTest {

  private static final UUID REPAIR = UUID.randomUUID();

  // ---- SET-2a ----

  @Test
  void 집주인_부담인데_세입자가_업체에_냈으면_집주인이_세입자에게_줄_후보다() {
    // SET-2a: 집주인 부담 65,000, 세입자가 업체에 65,000을 냈고 보낸 기록이 없다
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.LANDLORD, 65_000)),
            List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.ADD, 65_000));
  }

  @Test
  void 집주인이_세입자에게_보낸_기록이_있으면_후보는_0원이라_오르지_않는다() {
    // SET-2a "하지만 보낸 기록 65,000이 있으면 후보는 0원이라 오르지 않는다"
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.LANDLORD, 65_000)),
            List.of(
                paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000),
                paid(PayerKind.LANDLORD, PayeeKind.COUNTERPART, 65_000)));

    assertThat(RepairCandidates.of(repair)).isEmpty();
  }

  @Test
  void 일부만_보냈으면_남은_만큼이_후보다() {
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.LANDLORD, 65_000)),
            List.of(
                paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000),
                paid(PayerKind.LANDLORD, PayeeKind.COUNTERPART, 15_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.ADD, 50_000));
  }

  @Test
  void 세입자_부담인데_집주인이_냈으면_세입자가_집주인에게_줄_후보라_반환에서_뺀다() {
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.TENANT, 40_000)),
            List.of(paid(PayerKind.LANDLORD, PayeeKind.VENDOR, 40_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.DEDUCT, 40_000));
  }

  @Test
  void 나눈_만큼_각자_냈으면_후보가_없다() {
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.TENANT, 30_000), line(LineKind.LANDLORD, 70_000)),
            List.of(
                paid(PayerKind.TENANT, PayeeKind.VENDOR, 30_000),
                paid(PayerKind.LANDLORD, PayeeKind.VENDOR, 70_000)));

    assertThat(RepairCandidates.of(repair)).isEmpty();
  }

  @Test
  void 나눠서_합의했는데_한쪽이_다_냈으면_상대_몫이_후보다() {
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.TENANT, 30_000), line(LineKind.LANDLORD, 70_000)),
            List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 100_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.ADD, 70_000));
  }

  // ---- 제3자 몫 제외 ----

  @Test
  void 제3자_몫은_당사자_사이_후보에_넣지_않는다() {
    // 윗집 200,000·집주인 100,000, 세입자가 업체에 300,000을 냈다: 세입자와 집주인 사이에는 100,000만 오간다
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.THIRD_PARTY, 200_000), line(LineKind.LANDLORD, 100_000)),
            List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 300_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.ADD, 100_000));
  }

  @Test
  void 제3자가_낸_돈은_어느_당사자의_순_지출도_아니다() {
    // 윗집이 자기 몫 200,000을 업체에 냈고, 세입자가 집주인 몫 100,000을 냈다
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.THIRD_PARTY, 200_000), line(LineKind.LANDLORD, 100_000)),
            List.of(
                paid(PayerKind.THIRD_PARTY, PayeeKind.VENDOR, 200_000),
                paid(PayerKind.TENANT, PayeeKind.VENDOR, 100_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.ADD, 100_000));
  }

  @Test
  void 두_당사자가_모두_제3자에게만_빚졌으면_둘_사이_후보는_없다() {
    // 제3자가 업체에 다 냈고 부담은 두 당사자: 둘 다 제3자에게 줄 돈이라 정산(당사자 사이)에는 없다
    RepairMoney repair =
        agreed(
            List.of(line(LineKind.TENANT, 50_000), line(LineKind.LANDLORD, 50_000)),
            List.of(paid(PayerKind.THIRD_PARTY, PayeeKind.VENDOR, 100_000)));

    assertThat(RepairCandidates.of(repair)).isEmpty();
  }

  // ---- 돈 상태 ----

  @ParameterizedTest
  @EnumSource(
      value = AgendaStatus.class,
      names = {"NONE", "PENDING", "DISPUTE"})
  void 돈이_정해지지_않은_수리_건은_금액_없이_확인_대기로_올라온다(AgendaStatus status) {
    // 03 I "돈이 미정·이견인 수리 건은 바로 확인 대기 칸"
    RepairMoney repair =
        money(REPAIR, status, List.of(), List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Undecided(REPAIR));
  }

  @ParameterizedTest
  @EnumSource(
      value = AgendaStatus.class,
      names = {"NONE", "PENDING", "DISPUTE"})
  void 확인_전_지불만_있어도_확인_대기로_올라온다(AgendaStatus status) {
    // 확인된 지불은 없지만 지불 기록은 있다: 돈이 정해지는 중이라 정산에 보인다
    RepairMoney repair = new RepairMoney(REPAIR, status, List.of(), List.of(), true);

    assertThat(RepairCandidates.of(repair)).contains(new Undecided(REPAIR));
  }

  @ParameterizedTest
  @EnumSource(
      value = AgendaStatus.class,
      names = {"NONE", "PENDING", "DISPUTE"})
  void 지불_기록이_하나도_없는_수리_건은_정산에_올리지_않는다(AgendaStatus status) {
    // 정산에 올릴 돈이 없다. 수리 건 화면에만 그대로 보인다
    RepairMoney repair = new RepairMoney(REPAIR, status, List.of(), List.of(), false);

    assertThat(RepairCandidates.of(repair)).isEmpty();
  }

  @Test
  void 비용_없음이고_지불도_없으면_후보가_없다() {
    RepairMoney repair = money(REPAIR, AgendaStatus.NO_COST, List.of(), List.of());

    assertThat(RepairCandidates.of(repair)).isEmpty();
  }

  @Test
  void 비용_없음이고_상대_당사자에게_준_돈만_있으면_그_돈이_후보다() {
    // 상대 당사자에게 준 돈은 기준 금액에 들지 않아 비용 없음과 함께 있을 수 있다(#508). 세입자가 집주인에게 준 돈은 돌려받을 몫이다
    RepairMoney repair =
        money(
            REPAIR,
            AgendaStatus.NO_COST,
            List.of(),
            List.of(paid(PayerKind.TENANT, PayeeKind.COUNTERPART, 50_000)));

    assertThat(RepairCandidates.of(repair)).contains(new Amount(REPAIR, LineKind.ADD, 50_000));
  }

  @Test
  void 여러_수리_건에서_0원은_빼고_받은_순서대로_돌려준다() {
    UUID first = UUID.randomUUID();
    UUID zero = UUID.randomUUID();
    UUID noPayment = UUID.randomUUID();
    UUID undecided = UUID.randomUUID();

    assertThat(
            RepairCandidates.of(
                List.of(
                    money(
                        first,
                        AgendaStatus.AGREED,
                        List.of(line(LineKind.LANDLORD, 65_000)),
                        List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 65_000))),
                    money(zero, AgendaStatus.NO_COST, List.of(), List.of()),
                    money(noPayment, AgendaStatus.NONE, List.of(), List.of()),
                    new RepairMoney(undecided, AgendaStatus.NONE, List.of(), List.of(), true))))
        .containsExactly(new Amount(first, LineKind.ADD, 65_000), new Undecided(undecided));
  }

  // ---- 잘못된 입력 ----

  @Test
  void 합의했는데_줄이_없으면_거절한다() {
    assertThatThrownBy(() -> money(REPAIR, AgendaStatus.AGREED, List.of(), List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 확인된_지불이_있는데_지불_기록이_없다고_하면_거절한다() {
    assertThatThrownBy(() ->
            new RepairMoney(
                REPAIR,
                AgendaStatus.NONE,
                List.of(),
                List.of(paid(PayerKind.TENANT, PayeeKind.VENDOR, 10_000)),
                false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @EnumSource(
      value = PayeeKind.class,
      names = {"COUNTERPART"},
      mode = EnumSource.Mode.EXCLUDE)
  void 비용_없음인데_상대_당사자_말고_받은_확인된_지불이_있으면_거절한다(PayeeKind payee) {
    // 비용 없음은 확인된 합이 0일 때만 제안·동의되고 지불이 확인되면 풀린다(#508). 이 상태는 연결 코드의 버그다
    assertThatThrownBy(() ->
            money(
                REPAIR,
                AgendaStatus.NO_COST,
                List.of(),
                List.of(paid(PayerKind.TENANT, payee, 10_000))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 수리비_나누기_줄이_아니면_거절한다() {
    RepairMoney repair = agreed(List.of(line(LineKind.DEDUCT, 10_000)), List.of());

    assertThatThrownBy(() -> RepairCandidates.of(repair))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 수리비_나누기에_제외_상태는_없다() {
    RepairMoney repair = money(REPAIR, AgendaStatus.EXCLUDED, List.of(), List.of());

    assertThatThrownBy(() -> RepairCandidates.of(repair))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static RepairMoney agreed(List<MoneyLine> lines, List<ConfirmedPayment> payments) {
    return money(REPAIR, AgendaStatus.AGREED, lines, payments);
  }

  /** 지불 기록은 확인된 지불이 있을 때만 있다고 본다(확인 전 지불만 있는 경우는 테스트에서 따로 만든다). */
  private static RepairMoney money(
      UUID repair, AgendaStatus status, List<MoneyLine> lines, List<ConfirmedPayment> payments) {
    return new RepairMoney(repair, status, lines, payments, !payments.isEmpty());
  }

  private static MoneyLine line(LineKind kind, long amount) {
    return new MoneyLine(kind, kind == LineKind.THIRD_PARTY ? "윗집" : null, amount);
  }

  private static ConfirmedPayment paid(PayerKind payer, PayeeKind payee, long amount) {
    return new ConfirmedPayment(payer, payee, amount);
  }
}
