package com.chilsuitjo.back.respond.dto;

import com.chilsuitjo.back.settlement.rule.MoneyLeft;
import java.util.UUID;

/**
 * 홈 "수리비 정리가 남은 수리 건" 한 줄(06 4-2 {@code moneyLeft}, MONEY-5a·5b, #369 2단계). 판단은 C 창구({@code
 * MoneyLeftQuery.read})이고 홈은 호실 ID만 더한다. 수리 건마다 한 줄이다.
 *
 * @param roomRecordId 그 수리 건의 호실 기록
 * @param repairCaseId 수리 건
 * @param reason 남은 이유 하나({@code UNDECIDED}·{@code WAITING_AGREEMENT}·{@code DISPUTED}·{@code
 *     AMOUNT_GAP})
 * @param transfer 두 사람 사이에 오갈 금액. {@code AMOUNT_GAP}일 때만 있고, 그 밖에는 null(합의 전 금액은 보이지 않음)
 */
public record HomeMoney(
    UUID roomRecordId, UUID repairCaseId, MoneyLeft.Reason reason, MoneyLeft.Transfer transfer) {

  public static HomeMoney of(UUID roomRecordId, MoneyLeft.Left left) {
    return new HomeMoney(roomRecordId, left.repairCaseId(), left.reason(), left.transfer());
  }
}
