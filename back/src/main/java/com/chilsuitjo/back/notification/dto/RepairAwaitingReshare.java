package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 다시 공유할 때 받는 자리에 확인 요청을 열 수리 건 하나({@code RepairsAwaitingReshare}, #314 선행 계약 2번, #700). 답할 측은
 * {@code baseSide}의 상대다. {@link CorrectionAwaitingConfirm}과 같은 방식이다.
 *
 * @param repairCaseId 수리 건
 * @param kind 하자 확인({@code DEFECT_CONFIRM}, 아직 끝나지 않은 건) 또는 종료 확인({@code CLOSE_CONFIRM}, 종료 확인 대기
 *     건)
 * @param baseSide 확인을 요청할 측(응답 요청의 {@code requested_by_side})
 * @param factAt 요청을 열게 한 사실이 생긴 시각. 하자 확인은 수리 건을 등록한 시각, 종료 확인은 마지막으로 종료를 요청한 시각({@code
 *     REQUEST_CLOSE})이다. 부르는 쪽은 그 건에 같은 종류의 요청이 한 번도 없었거나, 이 시각이 그 종류의 마지막 요청이 닫힌 시각보다 뒤일 때만 연다(그
 *     판에 요청이 없었음, 03 1-4). 아니면 공유 중단({@code SHARING_STOPPED}) 등으로 닫힌 요청을 되살리는 것이라 열지 않는다
 */
public record RepairAwaitingReshare(
    UUID repairCaseId, RequestKind kind, PartySide baseSide, Instant factAt) {
  public RepairAwaitingReshare {
    Objects.requireNonNull(repairCaseId, "repairCaseId");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(baseSide, "baseSide");
    Objects.requireNonNull(factAt, "factAt");
    if (kind != RequestKind.DEFECT_CONFIRM && kind != RequestKind.CLOSE_CONFIRM) {
      throw new IllegalArgumentException("수리 건 확인 요청은 하자 확인·종료 확인뿐이에요: " + kind);
    }
  }
}
