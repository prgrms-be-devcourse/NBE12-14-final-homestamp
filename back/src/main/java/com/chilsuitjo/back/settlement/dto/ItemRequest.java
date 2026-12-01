package com.chilsuitjo.back.settlement.dto;

import com.chilsuitjo.back.proposal.rule.LineKind;
import java.util.UUID;

/**
 * 정산 항목 넣기(06 4-8 {@code POST /api/settlements/{id}/items}, SET-2). 직접 입력이면 방향·종류·금액·사유를, 후보 넣기면 수리
 * 건만(사유는 골라서) 보낸다.
 *
 * @param direction 보증금에서 빼면 {@code DEDUCT}, 더하면 {@code ADD}. 후보 넣기면 비움(서버가 정함)
 * @param category 종류(30자 이하, 예: "벽지 손상"). 후보 넣기면 비움
 * @param amount 금액(원). 1 이상. 후보 넣기면 비움(서버가 정함)
 * @param reason 사유. 직접 입력이면 꼭 있고, 후보 넣기면 없을 때 "수리 건에서 계산한 금액"
 * @param repairCaseId 후보 넣기의 수리 건. 있으면 후보 넣기다
 */
public record ItemRequest(
    LineKind direction, String category, Long amount, String reason, UUID repairCaseId) {

  /** 직접 입력. */
  public ItemRequest(LineKind direction, String category, Long amount, String reason) {
    this(direction, category, amount, reason, null);
  }
}
