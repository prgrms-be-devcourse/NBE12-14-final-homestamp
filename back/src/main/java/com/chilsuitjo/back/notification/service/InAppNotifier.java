package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.InfoCommand;

/**
 * 응답이 필요 없는 서비스 안 알림을 남긴다(03 K "서비스 안 알림": 알려 줌·서비스 안내). 원인 행동의 {@code save} 안에서 부른다. 읽음은 확인이 아니다.
 */
public interface InAppNotifier {

  /** 알림을 남기거나 하루 묶음에 더했으면 true, 받을 회원이 활동 중이 아니면 false. */
  boolean notify(InfoCommand command);
}
