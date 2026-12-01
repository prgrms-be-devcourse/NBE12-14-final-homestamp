package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.Objects;
import java.util.UUID;

/**
 * 초대할 때 받는 자리에 확인 요청을 열 수리 건 하나({@code RepairsAwaitingConfirm}, #370 SV-05). 답할 측은 {@code
 * baseSide}의 상대다.
 *
 * @param repairCaseId 수리 건
 * @param kind 하자 확인({@code DEFECT_CONFIRM}, 아직 끝나지 않은 건) 또는 종료 확인({@code CLOSE_CONFIRM}, 상대 없음으로 혼자
 *     끝낸 건)
 * @param baseSide 확인을 요청할 측(응답 요청의 {@code requested_by_side})
 */
public record RepairAwaitingConfirm(UUID repairCaseId, RequestKind kind, PartySide baseSide) {
  public RepairAwaitingConfirm {
    Objects.requireNonNull(repairCaseId, "repairCaseId");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(baseSide, "baseSide");
    if (kind != RequestKind.DEFECT_CONFIRM && kind != RequestKind.CLOSE_CONFIRM) {
      throw new IllegalArgumentException("수리 건 확인 요청은 하자 확인·종료 확인뿐이에요: " + kind);
    }
  }
}
