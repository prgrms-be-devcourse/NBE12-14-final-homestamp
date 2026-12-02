package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.InfoCommand;

/**
 * 응답이 필요 없는 서비스 안 알림을 남긴다(03 K "서비스 안 알림": 알려 줌·서비스 안내). 원인 행동의 {@code save} 안에서 부른다. 읽음은 확인이 아니다.
 */
public interface InAppNotifier {

  /** 알림을 남기거나 하루 묶음에 더했으면 true, 받을 회원이 활동 중이 아니면 false. */
  boolean notify(InfoCommand command);

  /**
   * 같은 받는 회원·같은 {@code onceKey}로는 한 줄만 남긴다(자동 마감 예고처럼 작업자가 다시 돌아도 한 번만 가야 하는 알림, #537). 키는 {@code
   * group_key}에 두고({@code ux_in_app_group}, V1) 이미 있으면 아무것도 하지 않는다(개수를 늘리거나 다시 안 읽음으로 두지 않음). 하루 묶음
   * 주제에는 쓰지 않는다.
   *
   * @return 새로 남겼으면 true. 이미 있었거나 받을 회원이 활동 중이 아니면 false
   */
  boolean notifyOnce(InfoCommand command, String onceKey);
}
