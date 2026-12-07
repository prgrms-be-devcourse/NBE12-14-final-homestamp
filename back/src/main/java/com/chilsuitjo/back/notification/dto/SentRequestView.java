package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeFailureCause;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeLine;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 보낸 쪽 통지 상태 한 줄의 HTTP 응답 한 건(06 4-9 {@code GET /api/rooms/{id}/sent-requests}, NOTI-4, #536).
 * 번호·자리·링크 토큰·업체 메시지 ID·보낼 예정 시각·미룬 이유는 담지 않는다.
 */
public record SentRequestView(
    UUID requestId,
    RequestKind kind,
    RequestTarget target,
    RequestStatus status,
    NoticeLine line,
    boolean renotified,
    Instant remainingUntil,
    boolean remainingEstimated,
    UUID resend,
    List<Step> history) {

  /**
   * 알림 이력 한 칸. 시각은 저장한 값 그대로이고 없으면 null이다.
   *
   * <p>{@code failureCause}는 최종 실패({@code FAILED})의 원인 가운데 받는 사람 탓이 아닌 것만 있다(#588): {@code
   * OPERATIONAL}은 우리 쪽 원인으로 확인된 실패, {@code OPERATIONAL_SUSPECTED}는 우리 쪽 원인으로 읽히지만 확인되지 않은 실패(업체에
   * 넘기지 못한 채 다시 시도를 포기한 것 포함)다. 둘 다 상대가 받지 못했다는 근거가 아니다. null은 원인 없음(받는 사람 쪽 실패, 또는 전달 결과를 확인 기한까지
   * 모름)이거나 실패가 아닌 통지다. 원인 없음도 "받지 않았다"는 확정이 아니다(06 NOTI-6a)
   */
  public record Step(
      NoticeKind kind,
      NoticeChannel channel,
      NoticeStatus status,
      Instant requestedAt,
      Instant sentAt,
      Instant deliveredAt,
      Instant viewedAt,
      Instant failedAt,
      NoticeFailureCause failureCause,
      Instant cancelledAt) {}

  /**
   * @param resend [다시 보내기]를 띄울 통지 ID(06 NOTI-6b). 그 요청의 최종 실패한 마지막 문자를 지금 다시 보낼 수 있을 때만 있고 아니면
   *     null이다. 화면은 이 ID로 {@code POST /api/notices/{id}/resend}를 부른다. 누른 뒤의 최종 검증은 실행 API가 한다
   */
  public static SentRequestView of(SentRequest sent, UUID resend) {
    return new SentRequestView(
        sent.requestId(),
        sent.request().kind(),
        sent.request().target(),
        sent.request().status(),
        sent.line(),
        sent.renotified(),
        sent.remainingUntil(),
        sent.remainingEstimated(),
        resend,
        sent.history().stream()
            .map(s ->
                new Step(
                    s.kind(),
                    s.channel(),
                    s.status(),
                    s.requestedAt(),
                    s.sentAt(),
                    s.deliveredAt(),
                    s.viewedAt(),
                    s.failedAt(),
                    s.failureCause(),
                    s.cancelledAt()))
            .toList());
  }
}
