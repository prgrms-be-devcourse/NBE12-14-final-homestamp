package com.chilsuitjo.back.repair.rule;

/**
 * 수리비 부담 합의 상태(03 E, 05 {@code repair_case.money_status}). 값은 V1 CHECK와 같다. 돈 규칙은 C의 {@code
 * ProposalTransitions}에 있고 B는 이 칸만 옮긴다.
 */
public enum MoneyStatus {
  UNDECIDED,
  PENDING,
  AGREED,
  DISPUTE,
  NO_COST;

  /**
   * 목록·상세에 보이는 값. 정산이 끝나면 기다리던 수리비 안은 비워지고 상태 칸은 그대로 남아({@code ProposalService.closeAllInRoom},
   * decisions 2026-11-29), 합의 대기({@code PENDING})가 기다리는 안 없이 남는다. 그 값은 미정으로 보인다(03 1-2 "합의 대기이면
   * 기다리는 안이 있다").
   *
   * @param settled 호실이 정산을 마쳤는지({@code RoomGate.settled})
   */
  public MoneyStatus forDisplay(boolean settled) {
    return settled && this == PENDING ? UNDECIDED : this;
  }
}
