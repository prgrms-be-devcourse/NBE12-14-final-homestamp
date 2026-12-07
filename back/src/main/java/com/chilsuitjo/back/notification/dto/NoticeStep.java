package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeFailureCause;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 보낸 측이 보는 통지 하나의 이력(03 K "알림 이력", 06 NOTI-4a "지난 단계는 시각과 함께"). 시각은 저장한 값 그대로이고 없으면 null이다(만들어 내지
 * 않는다).
 *
 * <p>받는 번호·자리, 링크 토큰, 업체 {@code messageId}, 묶음·전달 결과 조회 칸은 담지 않는다. 보낼 예정 시각({@code scheduled_for})도
 * 담지 않는다: 미룬 이유(밤·받는 번호 한도)와 정확한 시각을 보낸 측에 말하지 않는다(03 K "보낸 사람에게"). 미뤘다는 사실만 {@code deferred}로 준다.
 *
 * @param noticeId 통지 ID. 보낸 측이 이 통지로 할 수 있는 일(최종 실패 뒤 다시 보내기, NOTI-6b)을 가리킬 때 쓴다
 * @param kind 요청 통지({@code REQUEST}) 또는 재통지({@code RENOTIFY})
 * @param channel 문자 또는 서비스 안 알림
 * @param status 지금 상태
 * @param requestedAt 통지를 만든 시각({@code created_at}, "발송 요청됨")
 * @param sentAt 업체가 받은 시각
 * @param deliveredAt 전달된 시각
 * @param viewedAt 링크·알림을 연 시각
 * @param failedAt 최종 실패 시각
 * @param failureCause 최종 실패의 원인 가운데 받는 사람 탓이 아닌 것({@code notice.failure_cause}, #588). 받는 사람 탓이거나
 *     원인을 모르는 실패(전달 결과 확인 기한 만료 포함)와 실패가 아닌 통지는 null
 * @param cancelledAt 보내기 전 취소 시각(Q9). 그 칸 전에 취소된 통지는 null
 * @param deferred 발송 요청됨인데 밤·한도로 미뤘다("아침에 보낼게요")
 */
public record NoticeStep(
    UUID noticeId,
    NoticeKind kind,
    NoticeChannel channel,
    NoticeStatus status,
    Instant requestedAt,
    Instant sentAt,
    Instant deliveredAt,
    Instant viewedAt,
    Instant failedAt,
    NoticeFailureCause failureCause,
    Instant cancelledAt,
    boolean deferred) {

  public NoticeStep {
    Objects.requireNonNull(noticeId, "noticeId");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(channel, "channel");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(requestedAt, "requestedAt");
  }
}
