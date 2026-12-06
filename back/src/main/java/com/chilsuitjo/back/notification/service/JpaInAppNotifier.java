package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.entity.InAppNotification;
import com.chilsuitjo.back.notification.repository.InAppNotificationRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * DB({@code state.in_app_notification})에 남기는 {@link InAppNotifier}. 원인 업무의 트랜잭션 안에서만 저장하고({@code
 * MANDATORY}), 저장이 실패하면 예외가 그대로 올라가 원인 업무도 함께 되돌아간다(#106. 지금 부르는 곳은 수리 사진 추가 `REPAIR_PHOTO_ADDED`,
 * 가입의 번호 인증 해제 `PHONE_VERIFICATION_RELEASED`, 잘못 올린 사진 표시 `PHOTO_MARKED_WRONG`, 지불 확인으로 바뀐 수리비 전체
 * 금액 `REPAIR_TOTAL_CHANGED`, 링크 그만 받기의 `COUNTERPART_OPTED_OUT`, 사진 지우기 `PHOTO_ERASED`). 만료는 만든 시각 +
 * {@code notification.ttl}(06 0-1, 30일)이다.
 *
 * <p>하루 묶음 주제({@link com.chilsuitjo.back.notification.rule.InAppTopic#dailyDigest()})는 같은 받는 회원·같은
 * 호실·같은 날({@code app.zone})이면 새 줄 없이 개수를 더한다(NOTI-7b). 묶음 키 {@code <주제>:<호실>:<날짜>}는 여기서 만든다.
 */
@Service
public class JpaInAppNotifier implements InAppNotifier {

  /** {@code group_key} 칸 길이(V1 varchar(120)). */
  private static final int ONCE_KEY_MAX = 120;

  private final InAppNotificationRepository notifications;
  private final ActiveRecipients recipients;
  private final Clock clock;
  private final Duration ttl;
  private final ZoneId zone;

  public JpaInAppNotifier(
      InAppNotificationRepository notifications,
      ActiveRecipients recipients,
      Clock clock,
      @Value("${app.notification.ttl:30d}") Duration ttl,
      @Value("${app.zone}") ZoneId zone) {
    this.notifications = notifications;
    this.recipients = recipients;
    this.clock = clock;
    this.ttl = requireTtl(ttl);
    this.zone = zone;
  }

  /**
   * 알림 만료 설정({@code app.notification.ttl})을 확인한다. 응답 필요 알림({@link InAppResponseNotices})도 같은 값을 쓴다.
   */
  static Duration requireTtl(Duration ttl) {
    if (ttl == null || ttl.isNegative() || ttl.isZero() || ttl.getNano() % 1_000 != 0) {
      throw new IllegalArgumentException("app.notification.ttl은 0보다 크고 마이크로초 단위여야 해요");
    }
    return ttl;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean notify(InfoCommand command) {
    // 탈퇴했거나 탈퇴 중인 회원에게는 만들지 않는다. 받는 회원 행을 붙잡아 탈퇴의 알림 삭제와 순서를 정한다(ActiveRecipients, #424)
    if (!recipients.holdActive(command.recipientMemberId())) {
      return false;
    }
    Instant now = clock.instant();
    if (command.topic().dailyDigest()) {
      notifications.upsertDigest(
          Uuids.v7(),
          command.roomRecordId(),
          command.recipientMemberId(),
          command.topic().kind().name(),
          command.topic().name(),
          digestKey(command, now),
          now,
          now.plus(ttl));
      return true;
    }
    notifications.saveAndFlush(
        InAppNotification.ofTopic(
            command.recipientMemberId(),
            command.roomRecordId(),
            command.topic(),
            command.responseRequestId(),
            command.target() == null ? null : command.target().kind(),
            command.target() == null ? null : command.target().id(),
            now,
            now.plus(ttl)));
    return true;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean notifyOnce(InfoCommand command, String onceKey) {
    if (command.topic().dailyDigest()) {
      throw new IllegalArgumentException("하루 묶음 주제는 한 번만 키를 쓰지 않아요: " + command.topic());
    }
    if (command.target() != null) {
      throw new IllegalArgumentException("한 번만 남기는 알림에는 대상 기록을 두지 않아요: " + command.topic());
    }
    if (onceKey == null || onceKey.isBlank() || onceKey.length() > ONCE_KEY_MAX) {
      throw new IllegalArgumentException("onceKey는 1~" + ONCE_KEY_MAX + "자여야 해요");
    }
    if (!recipients.holdActive(command.recipientMemberId())) {
      return false;
    }
    Instant now = clock.instant();
    return notifications.insertOnce(
            Uuids.v7(),
            command.roomRecordId(),
            command.recipientMemberId(),
            command.topic().kind().name(),
            command.topic().name(),
            onceKey,
            now,
            now.plus(ttl))
        == 1;
  }

  /** {@code <주제>:<호실>:<app.zone 날짜>}. 예: {@code PHOTO_ERASED:<호실 ID>:2026-11-30}. */
  private String digestKey(InfoCommand command, Instant now) {
    return command.topic().name()
        + ":"
        + command.roomRecordId()
        + ":"
        + LocalDate.ofInstant(now, zone);
  }
}
