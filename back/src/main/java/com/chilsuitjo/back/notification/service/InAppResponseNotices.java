package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.entity.InAppNotification;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.InAppNotificationRepository;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 응답 필요 서비스 안 알림과 그 통지 줄(NOTI-1, 03 K "응답 필요", decisions 2026-11-29). 연결된 회원에게 새 응답 요청이 열리면 문자 설정과
 * 상관없이 알림함 한 줄({@code in_app_notification}, {@code RESPONSE})과 통지 한 줄({@code notice}, {@code
 * IN_APP}·{@code REQUEST})을 같은 트랜잭션에서 만든다. 문자는 설정이 켜져 있을 때 더하는 채널이다.
 *
 * <p>둘을 나눠 두는 이유: 알림함은 30일 뒤 지우고 탈퇴하면 바로 지운다(05 {@code in_app_notification}). 통지 줄은 보낸 측 상태 줄(03 K
 * "서비스 안 알림으로 알렸어요"·"열어 봤어요")과 기다림의 증거라 알림함과 함께 사라지면 안 된다.
 *
 * <p>통지 줄은 만들 때 {@code REQUESTED}이고 회원이 알림을 열면 {@code VIEWED}다. {@code delivered_at}은 적지 않는다(업체가
 * 확인한 문자 전달만 담음). 문자를 끈 회원의 기다림은 알림을 만든 시각부터지만(03 1-1 "타이머 시작점") 그것은 요청의 {@code
 * first_notified_at}에만 남는다.
 */
@Service
public class InAppResponseNotices {

  private final InAppNotificationRepository notifications;
  private final NoticeRepository notices;
  private final ResponseRequestRepository requests;
  private final ActiveRecipients recipients;
  private final NoticeWaitStart waitStart;
  private final Duration ttl;

  public InAppResponseNotices(
      InAppNotificationRepository notifications,
      NoticeRepository notices,
      ResponseRequestRepository requests,
      ActiveRecipients recipients,
      NoticeWaitStart waitStart,
      @Value("${app.notification.ttl:30d}") Duration ttl) {
    this.notifications = notifications;
    this.notices = notices;
    this.requests = requests;
    this.recipients = recipients;
    this.waitStart = waitStart;
    this.ttl = JpaInAppNotifier.requireTtl(ttl);
  }

  /**
   * 새 응답 요청의 응답 필요 알림과 통지 줄을 만든다({@link #notify}의 요청 통지). 받는 회원이 탈퇴했거나 탈퇴 중이면 아무것도 만들지 않는다.
   *
   * @param now 요청을 연 행동의 기록 시각. 알림·통지를 만든 시각이자 문자를 끈 회원의 기다림 시작점이라 요청 생성 시각과 같다
   * @return 만든 시각. 만들지 않았으면 빈 값
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Instant> open(
      ResponseRequest request, UUID recipientPartyId, UUID memberId, Instant now) {
    return notify(request, NoticeKind.REQUEST, recipientPartyId, memberId, now).map(n -> now);
  }

  /**
   * 응답 필요 알림과 그 통지 줄 한 쌍을 만든다. 통지를 먼저 저장하고 알림이 그 통지를 가리킨다({@code notice_id}, V18): 같은 요청에 첫 통지와
   * 재통지가 함께 있어도 읽음은 그 알림의 통지 하나만 바꾼다. 받는 회원이 탈퇴했거나 탈퇴 중이면 아무것도 만들지 않는다({@link ActiveRecipients},
   * #424). 요청 행이 DB에 먼저 들어가 있어야 한다(통지의 복합 외래 키).
   *
   * @param kind 요청 통지({@code REQUEST}) 또는 재통지({@code RENOTIFY})
   * @return 만든 통지({@code IN_APP}). 만들지 않았으면 빈 값
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Notice> notify(
      ResponseRequest request, NoticeKind kind, UUID recipientPartyId, UUID memberId, Instant now) {
    if (!recipients.holdActive(memberId)) {
      return Optional.empty();
    }
    Notice notice =
        notices.saveAndFlush(
            new Notice(
                request.getRoomRecordId(),
                request.getId(),
                null,
                recipientPartyId,
                kind,
                NoticeChannel.IN_APP,
                null,
                now));
    RequestTarget target = request.target();
    notifications.save(
        InAppNotification.ofResponse(
            memberId,
            request.getRoomRecordId(),
            request.getId(),
            notice.getId(),
            target == null ? null : target.kind(),
            target == null ? null : target.id(),
            now,
            now.plus(ttl)));
    return Optional.of(notice);
  }

  /**
   * 응답 필요 알림을 처음 읽었다. 부르는 쪽이 호실 행을 잠갔고 그 뒤 이 알림의 읽음을 이번에 남겼어야 한다({@code
   * InAppNotificationService.read}). 요청이 아직 열려 있으면(기다림·미확인) 그 알림의 통지 하나를 잠가 열람으로 바꾸고 {@link
   * NoticeWaitStart#reached}에 넘긴다: 요청 통지면 기다림을 시작하거나 더 이른 시각으로 당기고(이미 정한 재통지 기한은 그대로), 재통지면 미확인 기한을
   * 적는다. 답했거나 거뒀거나 닫힌 요청은 읽음만 남고 통지와 요청은 그대로다. 읽음은 응답이 아니다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void read(UUID noticeId, UUID responseRequestId, Instant at) {
    boolean open = requests.findById(responseRequestId).map(ResponseRequest::isOpen).orElse(false);
    if (!open) {
      return;
    }
    Notice notice =
        notices
            .findForUpdate(noticeId)
            .orElseThrow(() -> new IllegalStateException("알림이 가리키는 통지가 없어요"));
    if (notice.markInAppViewed(at)) {
      waitStart.reached(notice, at);
    }
  }
}
