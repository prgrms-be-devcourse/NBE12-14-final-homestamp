package com.chilsuitjo.back.respond.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.notification.dto.InAppNotificationView;
import com.chilsuitjo.back.respond.service.NotificationListService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 알림 목록 API(06 4-2 {@code GET /api/me/notifications}, NOTI-7). 상위 기록을 채우려고 {@code respond}에
 * 둔다(#801). 안 읽은 수·읽음은 {@code notification}의 {@code MeNotificationController}가 맡는다.
 */
@RestController
@RequiredArgsConstructor
public class NotificationListController {

  private final NotificationListService notifications;

  /** 내 알림 목록(만료 전, 응답 필요 먼저, 새것부터). 30일 뒤 만료라 쪽 나누기 없이 배열로 준다. */
  @GetMapping("/api/me/notifications")
  public List<InAppNotificationView> list(@LoginMember UUID memberId) {
    return notifications.list(memberId);
  }
}
