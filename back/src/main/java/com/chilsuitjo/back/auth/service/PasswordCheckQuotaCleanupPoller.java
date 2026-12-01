package com.chilsuitjo.back.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link PasswordCheckQuotaCleanup}을 켜질 때(첫 지연 뒤)와 일정 간격으로 돌린다(04 "켜질 때 + 일정 간격"). {@code
 * app.password-check.cleanup.enabled=false}면 만들지 않는다(정리를 직접 부르는 테스트). 한 번이 실패하면 예약 실행이 로그를 남기고 다음
 * 간격에 다시 돈다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    name = "app.password-check.cleanup.enabled",
    havingValue = "true",
    matchIfMissing = true)
class PasswordCheckQuotaCleanupPoller {

  private final PasswordCheckQuotaCleanup cleanup;

  @Scheduled(
      initialDelayString = "${app.password-check.cleanup.initial-delay-ms:60000}",
      fixedDelayString = "${app.password-check.cleanup.interval-ms:3600000}")
  void purge() {
    cleanup.purge();
  }
}
