package com.chilsuitjo.back.settlement.rule;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Amount;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.RepairMoney;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 홈의 "수리비 정리가 남은 수리 건" 판단(03 "돈이 남은 건", 06 MONEY-5a·5b, #369·#594). DB·Spring 없는 순수 함수다.
 *
 * <p>정산 후보({@link RepairCandidates})와 다른 점은 미정·합의 대기·이견을 지불 기록이 없어도 남은 건으로 본다는 것이다(MONEY-5a, 정산은 지불
 * 기록이 없는 미정 건을 올리지 않음, decisions 2026-11-29). 합의됨·비용 없음일 때 오갈 금액은 정산 후보와 같은 계산을 쓴다(제3자 몫 제외).
 *
 * <p>금액은 {@link Reason#AMOUNT_GAP}일 때만 준다. 합의 대기는 제안일 뿐이라 금액을 붙이면 합의하지 않은 금액이 확정된 빚처럼 보인다(#369 D 답,
 * 합의 전 금액은 효과가 없음).
 */
public final class MoneyLeft {

  private MoneyLeft() {}

  /** 수리 건 하나에 하나만 준다(이유가 여럿이어도 같은 건을 두 번 세지 않음, #369). */
  public enum Reason {
    /** 부담을 아직 정하지 않음. */
    UNDECIDED,
    /** 제안이 상대 답을 기다림. */
    WAITING_AGREEMENT,
    /** 이견. */
    DISPUTED,
    /** 합의됨·비용 없음인데 부담과 순 지출이 달라 두 사람 사이에 오갈 금액이 남음(MONEY-5b). */
    AMOUNT_GAP
  }

  /**
   * 두 사람 사이에 오갈 금액.
   *
   * @param fromSide 줄 측
   * @param toSide 받을 측
   * @param amount 0보다 큰 금액(원)
   */
  public record Transfer(PartySide fromSide, PartySide toSide, long amount) {

    public Transfer {
      Objects.requireNonNull(fromSide, "fromSide");
      Objects.requireNonNull(toSide, "toSide");
      if (amount <= 0) {
        throw new IllegalArgumentException("오갈 금액은 0보다 커요");
      }
    }
  }

  /**
   * 돈이 남은 수리 건 하나.
   *
   * @param repairCaseId 수리 건
   * @param reason 남은 이유
   * @param transfer {@link Reason#AMOUNT_GAP}일 때만 있고, 그 밖에는 null
   */
  public record Left(UUID repairCaseId, Reason reason, Transfer transfer) {

    public Left {
      Objects.requireNonNull(repairCaseId, "repairCaseId");
      Objects.requireNonNull(reason, "reason");
      if ((reason == Reason.AMOUNT_GAP) != (transfer != null)) {
        throw new IllegalArgumentException("금액은 AMOUNT_GAP일 때만 있어요");
      }
    }
  }

  /**
   * 수리 건 하나가 돈이 남았는지. 남지 않았으면 비어 있다.
   *
   * @throws IllegalArgumentException 수리비 나누기에 없는 상태({@code EXCLUDED})이거나 {@link RepairMoney}가 거절하는
   *     값이면(부르는 쪽 버그)
   */
  public static Optional<Left> of(RepairMoney repair) {
    UUID id = repair.repairCaseId();
    return switch (repair.status()) {
      case NONE -> Optional.of(new Left(id, Reason.UNDECIDED, null));
      case PENDING -> Optional.of(new Left(id, Reason.WAITING_AGREEMENT, null));
      case DISPUTE -> Optional.of(new Left(id, Reason.DISPUTED, null));
      case AGREED, NO_COST ->
          RepairCandidates.of(repair)
              .map(candidate -> new Left(id, Reason.AMOUNT_GAP, transfer((Amount) candidate)));
      case EXCLUDED -> throw new IllegalArgumentException("수리비 나누기에는 제외 상태가 없어요");
    };
  }

  /** 정산 항목 줄의 방향을 두 측으로: {@code ADD}는 집주인이 세입자에게, {@code DEDUCT}는 세입자가 집주인에게 준다. */
  private static Transfer transfer(Amount amount) {
    return amount.kind() == LineKind.ADD
        ? new Transfer(PartySide.LANDLORD, PartySide.TENANT, amount.amount())
        : new Transfer(PartySide.TENANT, PartySide.LANDLORD, amount.amount());
  }
}
