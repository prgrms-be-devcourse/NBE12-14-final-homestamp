package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.InspectionAwaitingReshare;
import java.util.List;
import java.util.UUID;

/**
 * 다시 공유할 때 확인 요청을 열 점검 방향을 읽는 포트(#737, #471 CONS-3, 03 1-4 "다시 공유한 뒤 새 확인 요청"). notification이 두고
 * inspection(A)이 구현한다. 초대 때는 {@link InspectionsAwaitingConfirm}을 쓴다. 따로 두는 것은 초대 포트가 "초대받는 자리는 아직
 * 항목을 더했을 수 없다"를 전제로 쓴 측 기준 점검만 주는데, 다시 공유에서는 그 전제가 맞지 않고 넘기는 칸({@code factAt})도 달라서다({@link
 * RepairsAwaitingReshare}와 같은 까닭).
 *
 * <p>상대가 공유를 그만둔 동안 남은 사람이 더하거나 보충한 점검 항목은 기록만 남고 확인 요청이 열리지 않는다(INSP-1d·1e, 03 H "잠기는 조건" "상대가
 * 그만뒀으면 보충은 남되 요청은 다시 열지 않는다"). 다시 공유를 저장한 같은 트랜잭션에서, 호실 기록 행을 잠그고 자리 상태를 바꾼 <b>뒤</b> 부른다.
 *
 * <p>대상은 inspection이 <b>기록 상태로만</b> 걸러서 준다. 점검 × 항목을 더한 측마다 하나다:
 *
 * <ul>
 *   <li>그 측이 더한 항목 가운데 확인 기다림({@code PENDING})이 있는 방향. 상대 측이 더한 항목, 잠긴 뒤·거주 종료 뒤 추가 항목, 보충해 확인
 *       기다림으로 돌아간 항목이 모두 든다. 점검 상태(작성 중·확인 요청·잠김, 잠긴 이유)는 가리지 않는다
 *   <li>빼는 것: 작성 중 점검의 쓴 측 항목(확인 요청을 보낼 때 함께 묻는다, 03 H), 보류·이견·상대 미확인 항목(이미 결과가 있다. 보류·이견은 [보충하고 다시
 *       확인 요청]이 따로 있다)
 *   <li>쓴 측 항목 없이 확인 요청 상태인 점검의 "하자 기록 없음" 확인(INSP-1c): 상대가 아직 확인하지 않았고 그 방향이 미확인으로 끝나지 않았으면 쓴 측
 *       방향을 주고, {@code factAt}은 마지막 [확인 요청] 시각이다. 상대가 공유를 그만둔 동안 보낸 [확인 요청]도 여기 든다. 그래서 다시 공유 때 점검
 *       방향은 이 포트 하나로 판정한다(#745 D 7303738566)
 * </ul>
 *
 * <p>공유 그만둔 시각은 받지 않는다. "그 항목에 요청이 있었나"는 요청 이력으로 가르므로, 요청 이력과 호실 단계({@code canOpen})·물을 수
 * 있는지({@code canAsk}, 공유 중단 제한·상대 탈퇴)는 부르는 쪽이 본다: {@link InspectionAwaitingReshare#factAt()}을 그 방향의
 * 마지막 점검 확인 요청과 견줘, 요청이 없었거나 그 요청이 닫힌 뒤에 생긴 사실만 연다. 그래서 공유 중단으로 닫힌 요청이 덮던 항목만 남은 방향은 되살리지 않고, 요청한
 * 쪽의 [확인 요청] 다시로 남긴다(03 6-6 8번, #314 Q6).
 *
 * <p>없으면 빈 목록이고, 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
public interface InspectionsAwaitingReshare {

  List<InspectionAwaitingReshare> ofResharing(UUID roomRecordId);
}
