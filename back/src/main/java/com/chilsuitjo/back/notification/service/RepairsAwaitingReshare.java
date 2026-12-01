package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.RepairAwaitingReshare;
import java.util.List;
import java.util.UUID;

/**
 * 다시 공유할 때 받는 자리에 확인 요청을 열 수리 건을 읽는 포트(CONS-3j·3l, #314 선행 계약 2번, #700, 03 1-4 "그 판에 요청이 없었으면
 * 만든다"). notification이 두고 repair(B)가 구현한다. 초대 때는 {@link RepairsAwaitingConfirm}을 쓰고, 고친 내용은 {@link
 * CorrectionsAwaitingConfirm}이다. 초대 포트와 따로 두는 것은 부르는 쪽이 다르고 넘기는 칸({@code factAt})이 달라서다.
 *
 * <p>상대가 공유를 그만둔 동안 남긴 하자·종료 요청은 기록만 남고 확인 요청이 열리지 않는다(CONS-3o, 불변식 18). 다시 공유를 저장한 같은 트랜잭션에서, 호실
 * 기록 행을 잠그고 자리 상태를 바꾼 <b>뒤</b> 부른다(공유 중단 제한이 풀린 뒤라야 대상에 든다, #314 A 답 3번). 둘 다 그만뒀다가 한쪽만 다시 공유했으면 남은
 * 제한 때문에 빠지고, 나머지가 다시 공유할 때 나온다(CONS-3f).
 *
 * <p>대상과 제외는 repair가 <b>기록 상태로만</b> 걸러서 준다. 건마다 하나다:
 *
 * <ul>
 *   <li>하자 확인: 시작 전·처리 중이고 하자 인정에 아직 답이 없는 건. 요청할 측은 등록한 측, {@code factAt}은 등록한 시각. 그만둔 사람이 등록한 새
 *       하자(CONS-3l)도, 남아 있던 사람이 등록해 요청이 열리지 않은 하자도 여기 든다
 *   <li>종료 확인: 종료 확인 대기 건. 요청할 측은 마지막으로 종료를 요청한 측, {@code factAt}은 그 종료 요청 시각(한 건에 종료 요청이 여러 번이면 판이
 *       나뉜다)
 *   <li>빼는 것: 처리 완료 건(혼자 끝내기는 물을 상대가 처음부터 없을 때만 되므로 공유 중단 동안 생기지 않음, 03 1-1. 상대 없이 끝낸 건은 초대 때 연다),
 *       상대 자리가 탈퇴일 때, 요청할 측이나 상대의 공유 중단 제한이 살아 있을 때
 * </ul>
 *
 * <p>공유 그만둔 시각은 받지 않는다. "그 판에 요청이 있었나"는 시각이 아니라 요청 이력으로 가르므로(#314 A 답 3번), 요청 이력과 호실 단계({@code
 * canOpen}, 거주 종료 뒤 하자 확인은 열지 않음)는 부르는 쪽이 본다(같은 판단을 두 곳에 두지 않음): {@link
 * RepairAwaitingReshare#factAt()}을 그 건·종류의 마지막 요청과 견줘, 요청이 없었거나 그 요청이 닫힌 뒤에 생긴 사실만 연다. 그래서 공유 중단으로
 * 닫힌 요청({@code SHARING_STOPPED})은 되살리지 않는다.
 *
 * <p>없으면 빈 목록이고, 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
public interface RepairsAwaitingReshare {

  List<RepairAwaitingReshare> ofResharing(UUID roomRecordId);
}
