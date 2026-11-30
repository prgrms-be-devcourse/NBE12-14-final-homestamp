package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.Objects;

/**
 * 다시 공유할 때 받는 자리에 고친 내용 확인 요청을 열 기록 하나({@code CorrectionsAwaitingConfirm}, #314 선행 계약 2번). 종류는 늘
 * {@code CORRECTION_CONFIRM}이라 칸이 없다. 답할 측은 {@code baseSide}의 상대다.
 *
 * @param target 확인 요청의 대상 = 고친 기록(수리 건·지불·점검 항목·송금, 입주일이면 호실 기록). 고친 내용 확인 요청은 기록당 하나라(05 2-4
 *     {@code response_request}, REP-7h) 고친 내용({@code CORRECTION_REQUEST})이 아니다
 * @param baseSide 확인을 요청할 측 = 고친 측(응답 요청의 {@code requested_by_side}). 한 기록은 원래 기록한 측만 고쳐 한 방향이다
 * @param lastWaitingAt 그 기록의 기다리는 고친 내용 중 가장 늦게 만든 시각. 요청이 기록당 하나라 부르는 쪽은 이 값으로 "공유 중단으로 닫힌 요청 뒤에
 *     새로 고친 것이 있나"를 가른다: 그 기록의 마지막 요청이 닫힌 시각보다 뒤면 열고, 아니면 닫힌 요청의 고친 내용뿐이라 되살리지 않는다(#651 D 리뷰)
 */
public record CorrectionAwaitingConfirm(
    RequestTarget target, PartySide baseSide, Instant lastWaitingAt) {
  public CorrectionAwaitingConfirm {
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(baseSide, "baseSide");
    Objects.requireNonNull(lastWaitingAt, "lastWaitingAt");
  }
}
