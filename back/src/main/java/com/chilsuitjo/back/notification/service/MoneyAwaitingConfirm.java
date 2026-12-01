package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 상대가 연결하거나 다시 공유할 때 열 돈 확인 요청을 읽는 포트(06 LINK-1e 둘째 줄, CONS-3j·3k, 03 1-4 "연결 전 상대" ②·"다시 공유한 뒤 새
 * 확인 요청", #471). notification이 두고 payment·proposal(C)이 각자 구현한다(두 도메인은 서로를 모름, 09 3장). 부르는 쪽은 {@code
 * List<MoneyAwaitingConfirm>}으로 받아 모두 부른다. {@link InspectionsAwaitingConfirm}과 같은 방식이다.
 *
 * <p>연결 전·공유 중단 중에는 지불·제안이 요청 없이 기록만 남는다({@code PaymentStateStore.openAmountConfirm}, {@code
 * ProposalStateStore.canAsk}). 이 포트는 그렇게 남은 것 가운데 지금 답할 차례인 것만 준다. 호실 단계·공유 중단·받을 자리처럼 요청을 열지 말지는
 * 부르는 쪽이 {@code WaitService.canAsk}로 거른다. 호실 행을 잠근 뒤 같은 트랜잭션에서 부른다.
 */
public interface MoneyAwaitingConfirm {

  /**
   * 받는 측에게 새로 열 돈 확인 요청.
   *
   * @param roomRecordId 잠근 호실
   * @param recipientSide 답할 측. 연결이면 연결한 측이고, 다시 공유면 두 측 모두로 한 번씩 부른다(양쪽이 차례로 그만둔 경우, #471 A
   *     7297501920 1번)
   * @param stoppedAt 다시 공유면 저장이 지우기 전의 그 측 공유 중단 시각, 연결이면 null. 지금 다시 공유는 금액 확인만 쓰므로 null로 부른다(제안
   *     판정 기준은 #471 C 답 대기)
   * @return 열 요청. 없으면 빈 목록. 이미 요청이 있었던 기록은 주지 않는다(닫힌 요청을 되살리지 않음, CONS-3j)
   */
  List<MoneyAwaiting> of(UUID roomRecordId, PartySide recipientSide, Instant stoppedAt);

  /**
   * 연결·다시 공유로 받는 측에게 보이게 된 기록의 공개 시각({@code first_shown_at})을 채운다(05 2-10). 요청을 여는 같은 트랜잭션에서 부른다.
   * 이미 채운 기록은 그대로 둔다. 공개 시각이 없는 기록이면 아무것도 하지 않는다.
   *
   * <p>받는 측의 보이는 범위가 실제로 열린 때(연결·다시 공유 저장으로 그 측 제한이 풀린 뒤)만 부른다. 아직 보이지 않는 측으로 부르면 보지 못한 기록에 공개 시각이
   * 찍힌다.
   *
   * @param roomRecordId 잠근 호실
   * @param recipientSide 보이는 범위가 열린 측(연결한 측, 다시 공유면 양쪽 제한이 모두 풀린 뒤의 두 측)
   * @param at 연결·다시 공유 시각
   */
  default void markShown(UUID roomRecordId, PartySide recipientSide, Instant at) {}
}
