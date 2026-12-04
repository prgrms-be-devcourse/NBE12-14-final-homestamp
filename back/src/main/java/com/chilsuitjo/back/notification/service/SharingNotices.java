package com.chilsuitjo.back.notification.service;

import java.util.UUID;

/**
 * 공유 그만두기·다시 공유의 서비스 안 알림(03 B "공유 그만두기"·"다시 공유하기", 6-2, 06 CONS-3, #314 7307399318·7308035785).
 * room의 저장({@code PartyStateStore.Stopping.save}·{@code Resuming.save})이 자리를 바꾸고 {@code flush}한 뒤
 * 같은 트랜잭션에서 한 번 부른다. A는 조건 없이 부르기만 하고 누구에게 남길지는 이 포트가 정한다(A 구현, D 리뷰).
 *
 * <p>모든 알림은 호실 알림이고 대상 기록·이름·건수를 담지 않는다(#116, #370 Q11). 문자는 없다. 받는 회원이 탈퇴했거나 지금 탈퇴 중이면 남기지 않는다
 * ({@code InAppNotifier}). 실패를 숨기지 않아 저장이 실패하면 그만두기·다시 공유도 되돌아간다. 같은 키로 다시 온 요청은 pipeline이 저장을 다시
 * 부르지 않으므로 알림도 한 번이다.
 */
public interface SharingNotices {

  /**
   * 그만둔 회원에게 결과 알림({@code SHARING_STOPPED})을, 그 호실에 연결된 상대 회원(공유를 그만둔 회원 포함)에게 {@code
   * COUNTERPART_SHARING_STOPPED}를 남긴다. 상대가 초대됨·번호만이면 회원이 아니라 상대 알림은 없다.
   *
   * @param roomRecordId 그만둔 호실
   * @param stoppedPartyId 방금 공유 중단으로 바뀐 자리 행 id
   * @return 남긴 알림 수(0~2)
   */
  int sharingStopped(UUID roomRecordId, UUID stoppedPartyId);

  /**
   * 그 호실에 연결된 상대 회원에게 {@code COUNTERPART_SHARING_RESUMED}(하루 묶음)를 남긴다. 다시 공유한 사람에게는 남기지 않는다(화면에서 바로
   * 봄).
   *
   * @param roomRecordId 다시 공유한 호실
   * @param resumedPartyId 방금 연결됨으로 바뀐 자리 행 id
   * @return 남겼으면 참
   */
  boolean sharingResumed(UUID roomRecordId, UUID resumedPartyId);
}
