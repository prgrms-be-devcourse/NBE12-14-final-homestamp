package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.InAppNotificationView;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.UnreadCount;
import com.chilsuitjo.back.notification.entity.InAppNotification;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.InAppNotificationRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.InAppKind;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.SoloReason;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원의 서비스 안 알림 목록·안 읽은 수·읽음(06 4-1 NOTI-7). 모두 로그인한 회원의 알림만 다룬다. 남의 알림·없는 알림·만료된 알림은 구분하지 않고 {@code
 * NOT_FOUND}다(있는지 드러내지 않음). 읽음은 응답이 아니다: 응답 필요 알림을 처음 읽으면 그 통지가 열람이 되고 기다림이 시작될 뿐 요청은 기다림 그대로다(06
 * NOTI-3c, {@link InAppResponseNotices#read}).
 */
@Service
@RequiredArgsConstructor
public class InAppNotificationService {

  private final InAppNotificationRepository notifications;
  private final InAppResponseNotices responses;
  private final ResponseRequestRepository requests;
  private final RoomGateReader rooms;
  private final Clock clock;

  /**
   * 내 알림 목록. 상위 기록({@code parent})은 비어 있고 {@code respond}의 목록 API가 채운다(#801). 미확인 알림은 그 요청이 미확인 때
   * 정한 혼자 진행 이유를 담는다(#868). 이유는 목록 전체에서 요청 ID를 모아 한 번에 읽는다(알림마다 읽지 않음).
   */
  @Transactional(readOnly = true)
  public List<InAppNotificationView> list(UUID memberId) {
    List<InAppNotification> rows = notifications.findVisible(memberId, clock.instant());
    Map<UUID, SoloReason> reasons = soloReasons(rows);
    return rows.stream()
        .map(n -> {
          InAppNotificationView line = view(n);
          SoloReason reason = unconfirmed(n) ? reasons.get(n.getResponseRequestId()) : null;
          return reason == null ? line : line.withSoloReason(reason);
        })
        .toList();
  }

  private Map<UUID, SoloReason> soloReasons(List<InAppNotification> rows) {
    List<UUID> ids =
        rows.stream()
            .filter(InAppNotificationService::unconfirmed)
            .map(InAppNotification::getResponseRequestId)
            .distinct()
            .toList();
    if (ids.isEmpty()) {
      return Map.of();
    }
    return requests.findAllById(ids).stream()
        .filter(r -> r.getSoloReason() != null)
        .collect(Collectors.toMap(ResponseRequest::getId, ResponseRequest::getSoloReason));
  }

  private static boolean unconfirmed(InAppNotification n) {
    return InAppTopic.REQUEST_UNCONFIRMED.name().equals(n.getTopicCode())
        && Objects.nonNull(n.getResponseRequestId());
  }

  @Transactional(readOnly = true)
  public UnreadCount unreadCount(UUID memberId) {
    return new UnreadCount(notifications.countUnread(memberId, clock.instant()));
  }

  /**
   * 읽음 표시. 이미 읽었으면 그대로 성공한다(처음 읽은 시각 유지).
   *
   * <p>응답 필요 알림을 처음 읽으면 같은 트랜잭션에서 그 요청의 통지와 기다림을 바꾼다. 그래서 문자 전달·링크 열람·응답과 같은 순서로 호실 행을 먼저 잠근다(호실 →
   * 알림 → 통지 → 요청, 09 3장 "잠금"). 잠그기 전 읽기는 남의 알림에 호실을 잠그지 않으려는 것이고, 주인·만료·읽음 여부는 잠근 뒤 읽음 표시의 조건으로 다시
   * 본다. 그사이 지워졌으면(탈퇴·만료 정리) {@code NOT_FOUND}이고 아무것도 바꾸지 않는다.
   */
  @Transactional
  public void read(UUID memberId, UUID notificationId) {
    Instant now = clock.instant();
    InAppNotification seen =
        notifications
            .findVisible(notificationId, memberId, now)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    // 응답 필요 알림은 늘 호실과 요청을 가진다(InAppNotification.ofResponse). DB가 모두 막지는 않아 없으면 읽음만 남긴다
    boolean response =
        seen.getKind() == InAppKind.RESPONSE
            && !seen.isRead()
            && seen.getRoomRecordId() != null
            && seen.getResponseRequestId() != null
            && seen.getNoticeId() != null;
    if (response) {
      rooms.lockAndRead(seen.getRoomRecordId(), Actor.server());
    }
    if (notifications.markReadIfUnread(notificationId, memberId, now) == 0) {
      if (notifications.findVisible(notificationId, memberId, now).isEmpty()) {
        throw new BusinessException(ErrorCode.NOT_FOUND);
      }
      return;
    }
    if (response) {
      responses.read(seen.getNoticeId(), seen.getResponseRequestId(), now);
    }
  }

  private static InAppNotificationView view(InAppNotification n) {
    return new InAppNotificationView(
        n.getId(),
        n.getKind(),
        n.getTopicCode(),
        n.getRoomRecordId(),
        n.getTargetKind() == null ? null : RequestTarget.of(n.getTargetKind(), n.getTargetId()),
        null,
        n.getCreatedAt(),
        n.isRead(),
        n.getGroupCount(),
        null,
        null,
        null,
        null);
  }
}
