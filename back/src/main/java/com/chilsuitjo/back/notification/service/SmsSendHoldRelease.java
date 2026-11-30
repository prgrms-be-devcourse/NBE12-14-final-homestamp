package com.chilsuitjo.back.notification.service;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 운영자가 전체 문자 보류를 푸는 길({@code app.sms.send-hold.release-before}, ISO 시각). 원인을 고친 뒤 그 시각을 넣은 판을 배포하면,
 * 앱이 시작할 때 그 전에 시작한 보류를 푼다. 그 뒤에 새로 시작한 보류는 풀지 않으므로 값을 남겨 두어도 된다. 설정은 PR 검토(두 사람)를 거쳐 배포되므로 따로 관리자
 * 승인 화면을 두지 않는다.
 *
 * <p>풀린 뒤 대기 문자는 보통 차례대로 다시 꺼내지며, 그때 보내기 직전 검사(요청 상태·번호·수신 거부·링크·한도)를 모두 다시 거친다. 결과를 모르는 ({@code
 * UNKNOWN}) 문자는 보류와 상관없이 다시 보내지 않는다.
 */
@Component
class SmsSendHoldRelease {

  static final String PROPERTY = "app.sms.send-hold.release-before";

  private final JpaSmsSendHold hold;
  private final Instant before;

  SmsSendHoldRelease(
      JpaSmsSendHold hold, Clock clock, @Value("${" + PROPERTY + ":}") String before) {
    this.hold = hold;
    this.before = parse(before);
    // 미래 시각이면 재시작마다 그 사이 새로 시작한 보류까지 풀린다
    if (this.before != null && this.before.isAfter(clock.instant())) {
      throw new IllegalStateException(PROPERTY + "는 지금보다 뒤일 수 없어요(원인을 고친 시각을 넣음)");
    }
  }

  @EventListener(ApplicationReadyEvent.class)
  void release() {
    if (before != null) {
      hold.releaseStartedBefore(before);
    }
  }

  static Instant parse(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Instant.parse(value.trim());
    } catch (DateTimeParseException e) {
      throw new IllegalStateException(PROPERTY + "는 ISO 시각(예: 2026-12-01T09:00:00Z)이어야 해요");
    }
  }
}
