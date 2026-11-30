package com.chilsuitjo.back.notification.rule;

/**
 * 수신 거부로 초대 번호를 비운 결과({@code InvitePhoneOptOuts}, #83). D가 이 값으로 {@code OPT_OUT} 행동·알림·혼자 진행 이유를
 * 남긴다.
 */
public enum InvitePhoneClearResult {
  /** 초대됨({@code INVITED}) 자리이고 번호가 같아 비웠다(옛 {@code REINVITED} 링크라도 번호가 같으면 여기). */
  CLEARED,
  /** 번호가 같아 비웠지만, 거절된 자리이거나 초대한 회원이 탈퇴한 자리라 상대에게 알릴 것이 없다. */
  CLEARED_QUIET,
  /** 비우지 않았다: 번호가 다름·이미 비움·연결되거나 탈퇴한 자리, 합류 전 기록, 정산 완료 호실. */
  UNCHANGED
}
