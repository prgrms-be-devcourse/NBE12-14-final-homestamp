package com.chilsuitjo.back.settlement.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Amount;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Undecided;
import com.chilsuitjo.back.settlement.rule.SettlementSheet.Deposit;
import com.chilsuitjo.back.settlement.rule.SettlementSheet.Item;
import com.chilsuitjo.back.settlement.rule.SettlementSheet.Sheet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 정산 세 칸과 합의된 항목으로 계산한 금액(03 I, 06 SET-3a)을 순수 함수로 본다. */
class SettlementSheetTest {

  private static final Deposit DEPOSIT = new Deposit(10_000_000L, null);

  // ---- SET-3a ----

  @Test
  void 합의된_항목만_계산하고_확인_대기_금액은_따로_보인다() {
    // SET-3a: 보증금 10,000,000, 합의 +65,000, 확인 대기 −150,000
    Item added = agreed(add(65_000));
    Item waiting = pending(deduct(150_000));

    Sheet sheet = SettlementSheet.of(DEPOSIT, List.of(added, waiting), List.of());

    assertThat(sheet.calculatedAmount()).isEqualTo(10_065_000L);
    assertThat(sheet.openDeduct()).isEqualTo(150_000);
    assertThat(sheet.openAdd()).isZero();
    assertThat(sheet.agreed()).containsExactly(added);
    assertThat(sheet.pending()).containsExactly(waiting);
  }

  @Test
  void 합의된_공제는_빼고_합의된_추가는_더한다() {
    Sheet sheet =
        SettlementSheet.of(
            DEPOSIT, List.of(agreed(deduct(500_000)), agreed(add(65_000))), List.of());

    assertThat(sheet.calculatedAmount()).isEqualTo(9_565_000L);
  }

  @Test
  void 공제가_보증금보다_크면_계산_금액은_음수다() {
    // 03 J 추가 송금: 합의된 항목으로 계산한 금액이 0보다 작으면 세입자가 더 보낸다
    Sheet sheet =
        SettlementSheet.of(
            new Deposit(1_000_000L, null), List.of(agreed(deduct(1_200_000))), List.of());

    assertThat(sheet.calculatedAmount()).isEqualTo(-200_000L);
  }

  @Test
  void 합의_뒤_바꾸자는_안이_있어도_지금_합의로_센다() {
    // SET-2d: "벽지 손상 · 50,000" 합의 뒤 40,000으로 바꾸자는 안 → 계산은 50,000 그대로
    Item item =
        new Item(
            UUID.randomUUID(), null, SettlementItemStatus.AGREED, deduct(50_000), deduct(40_000));

    Sheet sheet = SettlementSheet.of(DEPOSIT, List.of(item), List.of());

    assertThat(sheet.calculatedAmount()).isEqualTo(9_950_000L);
    assertThat(sheet.openDeduct()).isZero();
  }

  // ---- 세 칸 ----

  @Test
  void 이견_항목은_이견_칸이고_금액은_따로_더한다() {
    Item disputed =
        new Item(UUID.randomUUID(), null, SettlementItemStatus.DISPUTE, null, add(30_000));

    Sheet sheet = SettlementSheet.of(DEPOSIT, List.of(disputed), List.of());

    assertThat(sheet.dispute()).containsExactly(disputed);
    assertThat(sheet.openAdd()).isEqualTo(30_000);
    assertThat(sheet.calculatedAmount()).isEqualTo(10_000_000L);
  }

  @Test
  void 제외된_항목은_어느_칸에도_계산에도_없다() {
    Item excluded = new Item(UUID.randomUUID(), null, SettlementItemStatus.EXCLUDED, null, null);

    Sheet sheet = SettlementSheet.of(DEPOSIT, List.of(excluded), List.of());

    assertThat(sheet.agreed()).isEmpty();
    assertThat(sheet.pending()).isEmpty();
    assertThat(sheet.dispute()).isEmpty();
    assertThat(sheet.calculatedAmount()).isEqualTo(10_000_000L);
  }

  @Test
  void 돈이_정해지지_않은_수리_건은_확인_대기_칸에_함께_보인다() {
    UUID repair = UUID.randomUUID();

    Sheet sheet = SettlementSheet.of(DEPOSIT, List.of(), List.of(new Undecided(repair)));

    assertThat(sheet.undecidedRepairs()).containsExactly(repair);
    assertThat(sheet.candidates()).isEmpty();
  }

  // ---- 후보 ----

  @Test
  void 넣지_않은_후보는_후보로_보이고_계산에는_넣지_않는다() {
    Amount candidate = new Amount(UUID.randomUUID(), LineKind.ADD, 65_000);

    Sheet sheet = SettlementSheet.of(DEPOSIT, List.of(), List.of(candidate));

    assertThat(sheet.candidates()).containsExactly(candidate);
    assertThat(sheet.calculatedAmount()).isEqualTo(10_000_000L);
  }

  @Test
  void 이미_정산_항목으로_넣은_수리_건은_후보에서_뺀다() {
    UUID repair = UUID.randomUUID();
    Item placed =
        new Item(UUID.randomUUID(), repair, SettlementItemStatus.PENDING, null, add(65_000));

    Sheet sheet =
        SettlementSheet.of(
            DEPOSIT, List.of(placed), List.of(new Amount(repair, LineKind.ADD, 65_000)));

    assertThat(sheet.candidates()).isEmpty();
    assertThat(sheet.pending()).containsExactly(placed);
  }

  // ---- 보증금 확인 전 ----

  @Test
  void 보증금이_확인되기_전이면_계산_금액은_없고_적힌_보증금으로_참고값을_준다() {
    // 03 I 보증금 제안: 확인 전에도 정산은 막히지 않음, 제안 금액 기준 참고값을 따로
    Sheet sheet =
        SettlementSheet.of(new Deposit(null, 8_000_000L), List.of(agreed(add(65_000))), List.of());

    assertThat(sheet.calculatedAmount()).isNull();
    assertThat(sheet.referenceAmount()).isEqualTo(8_065_000L);
  }

  @Test
  void 보증금을_적지_않았으면_계산_금액도_참고값도_없다() {
    Sheet sheet = SettlementSheet.of(Deposit.NOT_ENTERED, List.of(agreed(add(65_000))), List.of());

    assertThat(sheet.calculatedAmount()).isNull();
    assertThat(sheet.referenceAmount()).isNull();
  }

  @Test
  void 보증금이_확인됐으면_참고값은_없다() {
    Sheet sheet = SettlementSheet.of(new Deposit(10_000_000L, 9_000_000L), List.of(), List.of());

    assertThat(sheet.calculatedAmount()).isEqualTo(10_000_000L);
    assertThat(sheet.referenceAmount()).isNull();
  }

  // ---- 잘못된 입력 ----

  @Test
  void 합의된_항목에_합의한_줄이_없으면_거절한다() {
    assertThatThrownBy(
            () -> new Item(UUID.randomUUID(), null, SettlementItemStatus.AGREED, null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 정산_항목_줄이_아니면_거절한다() {
    assertThatThrownBy(() ->
            new Item(
                UUID.randomUUID(),
                null,
                SettlementItemStatus.PENDING,
                null,
                new MoneyLine(LineKind.TENANT, null, 10_000)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Item agreed(MoneyLine line) {
    return new Item(UUID.randomUUID(), null, SettlementItemStatus.AGREED, line, null);
  }

  private static Item pending(MoneyLine line) {
    return new Item(UUID.randomUUID(), null, SettlementItemStatus.PENDING, null, line);
  }

  private static MoneyLine deduct(long amount) {
    return new MoneyLine(LineKind.DEDUCT, null, amount);
  }

  private static MoneyLine add(long amount) {
    return new MoneyLine(LineKind.ADD, null, amount);
  }
}
