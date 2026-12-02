package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.Objects;

/**
 * 상대가 연결하거나 다시 공유할 때 새로 열 돈 확인 요청 하나({@code MoneyAwaitingConfirm}, #471). 답할 측은 {@code
 * requestedBySide}의 상대다.
 *
 * @param kind {@code AMOUNT_CONFIRM}(지불), {@code PROPOSAL}(돈 안건의 기다리는 안) 또는 {@code
 *     RECEIPT_CONFIRM}(정산 송금의 수령 확인)
 * @param target 요청 대상. 지불이면 {@code PAYMENT}, 제안이면 안건(수리비 부담 {@code REPAIR_CASE}·정산 항목 {@code
 *     SETTLEMENT_ITEM}·보증금 {@code SETTLEMENT}), 수령 확인이면 {@code SETTLEMENT_TRANSFER} — 지금 여는 요청과 같은
 *     대상
 * @param requestedBySide 기록하거나 안을 낸 측(응답 요청의 {@code requested_by_side})
 */
public record MoneyAwaiting(RequestKind kind, RequestTarget target, PartySide requestedBySide) {

  public MoneyAwaiting {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(requestedBySide, "requestedBySide");
    if (kind != RequestKind.AMOUNT_CONFIRM
        && kind != RequestKind.PROPOSAL
        && kind != RequestKind.RECEIPT_CONFIRM) {
      throw new IllegalArgumentException("돈 확인 요청이 아니에요: " + kind);
    }
    if (kind == RequestKind.RECEIPT_CONFIRM && target.kind() != TargetKind.SETTLEMENT_TRANSFER) {
      throw new IllegalArgumentException("수령 확인은 송금에만 열어요: " + target);
    }
  }
}
