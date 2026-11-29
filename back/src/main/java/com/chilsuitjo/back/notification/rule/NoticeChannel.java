package com.chilsuitjo.back.notification.rule;

/**
 * 통지를 보내는 길(05 {@code notice.channel}). 연결된 회원의 새 요청에는 늘 {@code IN_APP}(응답 필요 알림)이 생기고, 문자를 켰으면
 * {@code SMS}가 더해진다(NOTI-1).
 */
public enum NoticeChannel {
  SMS,
  IN_APP
}
