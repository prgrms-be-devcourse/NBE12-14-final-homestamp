package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 다시 공유할 때 확인 요청을 열 점검 한 방향({@code InspectionsAwaitingReshare}, #737). 점검 확인 요청은 점검 × 요청한 측마다
 * 하나라서(03 H "잠기는 조건") 항목이 아니라 방향으로 준다. 답할 측은 {@code baseSide}의 상대다. {@link RepairAwaitingReshare}와
 * 같은 방식이다.
 *
 * @param inspectionId 점검
 * @param baseSide 확인을 요청할 측 = 그 방향의 항목을 더한 측(응답 요청의 {@code requested_by_side})
 * @param factAt 그 방향의 확인 기다림 항목 가운데 가장 늦은 사실 시각. 항목마다 더한 시각과 마지막 보충 시각 중 늦은 것이다. 부르는 쪽은 그 방향에 점검 확인
 *     요청이 한 번도 없었거나, 이 시각이 그 방향의 마지막 요청이 닫힌 시각보다 뒤일 때만 연다(그 항목에 요청이 없었음, 03 1-4). 아니면 공유 중단({@code
 *     SHARING_STOPPED}) 등으로 닫힌 요청을 되살리는 것이라 열지 않는다
 */
public record InspectionAwaitingReshare(UUID inspectionId, PartySide baseSide, Instant factAt) {
  public InspectionAwaitingReshare {
    Objects.requireNonNull(inspectionId, "inspectionId");
    Objects.requireNonNull(baseSide, "baseSide");
    Objects.requireNonNull(factAt, "factAt");
  }
}
