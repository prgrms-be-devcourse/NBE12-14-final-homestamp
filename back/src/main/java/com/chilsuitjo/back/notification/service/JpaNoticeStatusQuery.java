package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.NoticeStep;
import com.chilsuitjo.back.notification.dto.SentRequest;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeLine;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DB({@code state.response_request}·{@code state.notice})로 읽는 {@link NoticeStatusQuery}. 요청 한 번·통지
 * 한 번 읽는다.
 */
@Service
public class JpaNoticeStatusQuery implements NoticeStatusQuery {

  private static final EnumSet<NoticeKind> SENT_TO_COUNTERPART =
      EnumSet.of(NoticeKind.REQUEST, NoticeKind.RENOTIFY);

  private final ResponseRequestRepository requests;
  private final NoticeRepository notices;
  private final Duration unconfirmedAfter;
  private final Clock clock;

  public JpaNoticeStatusQuery(
      ResponseRequestRepository requests,
      NoticeRepository notices,
      @Value("${app.wait.unconfirmed:24h}") Duration unconfirmedAfter,
      Clock clock) {
    this.requests = requests;
    this.notices = notices;
    this.clock = clock;
    this.unconfirmedAfter = WaitDurations.require(unconfirmedAfter, "app.wait.unconfirmed");
  }

  @Override
  @Transactional(readOnly = true)
  public List<SentRequest> sentBy(UUID roomRecordId, PartySide side) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(side, "side");
    List<ResponseRequest> sent = requests.findRequestedBy(roomRecordId, side);
    if (sent.isEmpty()) {
      return List.of();
    }
    Instant now = clock.instant();
    Map<UUID, List<NoticeStep>> byRequest =
        notices
            .findForRequests(
                roomRecordId,
                sent.stream().map(ResponseRequest::getId).toList(),
                SENT_TO_COUNTERPART)
            .stream()
            .collect(
                Collectors.groupingBy(
                    Notice::getResponseRequestId,
                    LinkedHashMap::new,
                    Collectors.mapping(n -> step(n, now), Collectors.toList())));
    return sent.stream()
        .map(r -> {
          List<NoticeStep> history = byRequest.getOrDefault(r.getId(), List.of());
          Remaining remaining = remaining(r, now);
          return new SentRequest(
              r.getId(),
              JpaWaitService.view(r),
              NoticeLine.of(history),
              NoticeLine.renotified(history),
              remaining.until(),
              remaining.estimated(),
              history);
        })
        .toList();
  }

  private static NoticeStep step(Notice n, Instant now) {
    return new NoticeStep(
        n.getId(),
        n.getKind(),
        n.getChannel(),
        n.getStatus(),
        n.getCreatedAt(),
        n.getSentAt(),
        n.getDeliveredAt(),
        n.getViewedAt(),
        n.getFailedAt(),
        n.getFailureCause(),
        n.getCancelledAt(),
        n.isDeferred(now));
  }

  private record Remaining(Instant until, boolean estimated) {
    static final Remaining NONE = new Remaining(null, false);
  }

  /**
   * 남은 시간의 기한(06 NOTI-4b). 받기 전(기다림 시작 전)이나 기다리는 중이 아니면 없다. 미확인 기한이 정해졌으면 그것(확정). 아니면 재통지 기한 +
   * {@code wait.unconfirmed} 추정값이고, 그 추정이 이미 지났으면 주지 않는다: 재통지가 밤에 미뤄지거나 실패·건너뛰면 요청은 여전히 기다림이라 지난
   * 기한을 보이면 미확인처럼 보인다(#538 리뷰). 미확인은 요청 상태로만 보인다.
   */
  private Remaining remaining(ResponseRequest r, Instant now) {
    if (r.getStatus() != RequestStatus.WAITING || !r.isWaitStarted()) {
      return Remaining.NONE;
    }
    if (r.getUnconfirmedDueAt() != null) {
      return new Remaining(r.getUnconfirmedDueAt(), false);
    }
    if (r.getRenotifyDueAt() == null) {
      return Remaining.NONE;
    }
    Instant estimate = r.getRenotifyDueAt().plus(unconfirmedAfter);
    return estimate.isAfter(now) ? new Remaining(estimate, true) : Remaining.NONE;
  }
}
