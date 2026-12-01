package com.chilsuitjo.back.repair.dto;

import com.chilsuitjo.back.payment.dto.ConfirmedPayment;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.repair.rule.MoneyStatus;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 홈의 돈이 남은 건(06 MONEY-5)과 정산 후보(SET-2a)를 판단할 수리 건 하나의 돈 사실(읽기 전용, {@code
 * RepairListService.moneyFacts}·{@code settlementMoneyFacts}). 보이는 범위는 수리 건 목록·상세와 같다.
 *
 * @param repairCaseId 수리 건
 * @param status 목록 줄과 같은 부담 상태(공유를 그만둔 뒤에는 그 시각까지로 다시 계산, 정산 완료 뒤 합의 대기는 미정)
 * @param agreedLines 보이는 합의한 안의 줄. 합의가 없거나 비용 없음이면 빈 목록
 * @param confirmedPayments 보이는 맞아요 지불의 같이 확인한 판
 * @param anyPayment 보이는 지불이 하나라도 있는지(확인 전 포함)
 */
public record RepairMoneyFacts(
    UUID repairCaseId,
    MoneyStatus status,
    List<MoneyLine> agreedLines,
    List<ConfirmedPayment> confirmedPayments,
    boolean anyPayment) {

  public RepairMoneyFacts {
    Objects.requireNonNull(repairCaseId, "repairCaseId");
    Objects.requireNonNull(status, "status");
    agreedLines = List.copyOf(agreedLines);
    confirmedPayments = List.copyOf(confirmedPayments);
  }
}
