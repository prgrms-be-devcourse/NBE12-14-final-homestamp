package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.CorrectionAwaitingConfirm;
import java.util.List;
import java.util.UUID;

/**
 * 다시 공유할 때 받는 자리에 고친 내용 확인 요청({@code CORRECTION_CONFIRM})을 열 기록을 읽는 포트(#314 선행 계약 2번, 03 1-4 "그 판에
 * 요청이 없었으면 만든다"). notification이 두고 correction(B)이 구현한다. {@link RepairsAwaitingConfirm}과 같은 방식이다.
 *
 * <p>상대가 공유를 그만뒀거나 탈퇴한 동안 고친 내용은 기록만 남고 확인 요청은 열리지 않는다(#314 (iii), #569). 상대가 다시 공유하면 notification이
 * 같은 트랜잭션에서 이 포트를 불러 그 기록들의 요청을 연다. 초대 때는 부르지 않는다(고친 내용은 같이 확인한 기록에만 생겨 상대는 이미 연결된 적이 있음).
 *
 * <p>호실 기록 행을 잠근 뒤 같은 트랜잭션에서 부른다. 대상과 제외는 correction이 <b>기록 상태로만</b> 걸러서 준다:
 *
 * <ul>
 *   <li>대상: 기다리는({@code WAITING}) 고친 내용이 하나라도 남은 기록. 기록마다 하나다(요청이 기록당 하나, 05 2-4). 그 기록의 기다리는 고친 내용
 *       중 가장 늦게 만든 시각({@code lastWaitingAt})을 함께 준다. 부르는 쪽은 그 시각이 그 기록의 마지막 요청이 닫힌 시각보다 뒤일 때만 연다(중단
 *       동안 새로 고침. 아니면 닫힌 요청을 되살리는 것이라 열지 않음, #651 D 리뷰)
 *   <li>빼는 것: 고친 측이나 상대의 공유 중단 제한이 살아 있을 때, 상대 자리가 탈퇴일 때. 요청 이력(그 판에 이미 물었는지)과 호실 단계({@code
 *       canOpen})는 부르는 쪽이 본다(같은 판단을 두 곳에 두지 않음)
 * </ul>
 *
 * <p>없으면 빈 목록이고, 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
public interface CorrectionsAwaitingConfirm {

  List<CorrectionAwaitingConfirm> of(UUID roomRecordId);
}
