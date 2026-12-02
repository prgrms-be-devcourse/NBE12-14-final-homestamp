package com.chilsuitjo.back.notification.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.notification.dto.UnreadCount;
import com.chilsuitjo.back.notification.service.InAppNotificationService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 서비스 안 알림 API(06 4-1 {@code /api/me/notifications}, NOTI-7). 목록은 상위 기록을 채우려고 {@code respond}의
 * {@code NotificationListController}가 맡는다(#801).
 */
@RestController
@RequiredArgsConstructor
public class MeNotificationController {

  private final InAppNotificationService notifications;

  @GetMapping("/api/me/notifications/unread-count")
  public UnreadCount unreadCount(@LoginMember UUID memberId) {
    return notifications.unreadCount(memberId);
  }

  /** 읽음(응답이 아님, 기다림 타이머는 그대로). 남의 알림이면 404. */
  @PostMapping("/api/me/notifications/{id}/read")
  public ResponseEntity<Void> read(@PathVariable UUID id, @LoginMember UUID memberId) {
    notifications.read(memberId, id);
    return ResponseEntity.noContent().build();
  }
}
