package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import java.util.UUID;

/**
 * 상대 탈퇴를 남은 사람에게 알린다(03 6-4, 06 KEEP-4b, #314 선행 계약 4). room의 탈퇴 저장({@code
 * RoomWithdrawalService.leave})이 자리를 탈퇴함으로 바꾼 뒤 호실마다 부른다.
 *
 * <p>받는 사람은 그 호실의 남은 자리가 <b>연결된 회원</b>일 때만이다(공유를 그만둔 회원 포함, 03 6-4 "남은 사람이 공유를 그만뒀어도"). 초대됨·번호만·상대
 * 없음·거절·이미 탈퇴함(06 KEEP-4a, 둘 다 탈퇴)이면 아무것도 만들지 않는다. 받는 회원이 지금 탈퇴 중이면 {@code InAppNotifier}가 건너뛴다.
 *
 * <p>알림은 주제 {@code COUNTERPART_WITHDRAWN} 하나이고 건수·이름·사유를 담지 않는다(#370 Q11, #601 A 답). 닫힌 요청은 기록마다
 * "확인 없음 · 상대 탈퇴"로 보인다. 남은 사람이 공유를 그만둔 동안 탈퇴자가 남긴 기록이 이제 보이면({@code revealed}, room이 판단) 대신 {@code
 * COUNTERPART_WITHDRAWN_REVEALED}를 남기고 화면이 "공유를 그만뒀던 동안 남긴 기록도 이제 보여요"를 더한다(건수 없음, #314 7308035785
 * 2번). 탈퇴는 회원마다 한 번이고, 다시 하는 탈퇴 저장은 같은 트랜잭션째 되돌아가 알림도 남지 않으므로 따로 막지 않는다. 실패를 숨기지 않아 저장이 실패하면 탈퇴도
 * 되돌아간다(#116 "원인과 같은 트랜잭션"). 호실을 잠근 트랜잭션 안에서 부른다.
 */
public interface CounterpartWithdrawalNotices {

  /**
   * @param roomRecordId 탈퇴한 회원이 있던 호실
   * @param withdrawerSide 탈퇴한 회원의 자리
   * @param revealed 남은 사람이 공유를 그만둔 동안 탈퇴자가 남긴 기록이 이 탈퇴로 보이게 되나(room의 {@code WithdrawalReveal})
   * @return 알림을 남겼으면 참(남은 사람이 연결된 회원이 아니거나 탈퇴 중이면 거짓)
   */
  boolean counterpartWithdrew(UUID roomRecordId, PartySide withdrawerSide, boolean revealed);
}
