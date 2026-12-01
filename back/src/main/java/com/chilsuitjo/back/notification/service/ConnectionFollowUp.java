package com.chilsuitjo.back.notification.service;

import java.util.UUID;

/**
 * 초대받은 사람이 연결한 뒤 이어지는 일(03 1-4 "연결하는 순간", 06 LINK-1g, #532 (가)). room의 연결 저장({@code
 * PartyStateStore.Connecting.save})이 자리 연결 → 호실 표시 → {@code flush} → 초대 링크 무효 다음, 같은 트랜잭션에서 한 번
 * 부른다. A는 조건 없이 부르기만 하고 알릴지는 이 포트가 정한다.
 *
 * <p>지금 하는 일: 초대한 쪽(연결한 자리의 상대)이 <b>연결된 회원</b>이면(공유를 그만둔 회원 포함) 주제 {@code COUNTERPART_CONNECTED} 호실
 * 알림을 하나 남긴다. 문자는 없다. 초대한 측이 탈퇴했거나 지금 탈퇴 중이면 남기지 않는다. [연결하지 않기]는 연결이 아니라서 이 포트를 부르지 않는다.
 *
 * <p>돈 기록(지불·제안)의 요청을 연결 때 여는 일은 #471의 포트가 들어오면 이 안에서 같은 트랜잭션으로 부른다. 하자·점검·종료는 초대 때 이미 열려 연결해도 그대로라
 * 여기서 다시 열지 않는다.
 *
 * <p>같은 연결을 다시 보내도 A가 이 포트를 다시 부르지 않는다(#532 A 답). 실패를 숨기지 않아 저장이 실패하면 연결도 되돌아간다. 시각은 받지 않고 알림 저장이
 * 요청 시각({@code requestContext.at()})을 쓴다.
 */
public interface ConnectionFollowUp {

  /**
   * @param roomRecordId 연결한 호실
   * @param connectedPartyId 방금 연결된 자리 행 id({@code party.id})
   * @return 초대한 쪽에 알림을 남겼으면 참
   */
  boolean onConnected(UUID roomRecordId, UUID connectedPartyId);

  /**
   * 공유를 그만뒀던 회원이 다시 공유한 뒤(CONS-3j~3m, #471 7298952277 4번). room의 다시 공유 저장({@code
   * PartyStateStore.Resuming.save})이 자리를 연결됨으로 바꾸고 {@code flush}한 뒤 같은 트랜잭션에서 한 번 부른다. 그만둔 동안 요청 없이
   * 남은 수리 건(하자 확인·종료 확인, {@link RepairsAwaitingReshare})과 고친 내용({@link
   * CorrectionsAwaitingConfirm})의 확인 요청을 받는 측 둘 다로 연다. 열 수 없는 단계({@code canOpen})·{@link
   * WaitService#canAsk}가 막는 것·그 판에 이미 물은 것(그 건·종류의 마지막 요청이 사실이 생긴 뒤에 닫히지 않았으면)은 열지 않는다. 그래서 공유 중단으로
   * 닫힌 요청을 되살리지 않는다. 돈 기록(지불·제안)은 그만둔 시각을 판정에 쓸지 C 답을 기다려 아직 열지 않는다. 실패하면 다시 공유도 되돌아간다.
   *
   * @param roomRecordId 다시 공유한 호실
   * @param resumedPartyId 다시 공유한 자리 행 id
   * @return 새로 연 요청 수
   */
  int onResharing(UUID roomRecordId, UUID resumedPartyId);
}
