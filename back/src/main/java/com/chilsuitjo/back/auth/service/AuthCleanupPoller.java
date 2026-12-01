package com.chilsuitjo.back.auth.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 만료된 휴대폰 인증 행({@link PhoneVerificationCleanup})과 리프레시 토큰({@link RefreshTokenCleanup})의 정리를 켜질 때(첫
 * 지연 뒤)와 일정 간격으로 돌린다(04 "켜질 때 + 일정 간격", #587·#650). 정해진 시각이 아니라 간격이라 밤에 앱이 꺼져 있어도 다음에 켜질 때 따라잡는다.
 *
 * <p>둘은 따로 돈다: 한쪽이 실패해도 다른 정리는 돈다. 실패는 예외 이름만 남기고 다음 간격에 다시 돈다. {@code
 * app.auth.cleanup.enabled=false}면 만들지 않는다(정리를 직접 부르는 테스트). 예약 실행 자체는 {@code global/scheduler}가
 * 켠다(09 3장).
 *
 * <p>인증 요청 남용 제한은 지우지 않는다: 하루 횟수(오늘 만든 행)·다시 받기 간격(마지막 행)·쓸 수 있는 인증 표가 읽는 행은 {@link
 * PhoneVerificationCleanup}이 남기고, IP·전체 문자 한도는 다른 표({@code rate_counter})다.
 *
 * <p>블루/그린 두 앱이 함께 돌아도 된다: 두 정리 모두 지울 줄을 {@code SKIP LOCKED}로 골라 서로 기다리지 않고, 이미 지운 줄은 다시 지우지 않는다.
 * 전환 전 이전 앱의 요청에도 영향이 없다: 지우는 리프레시 토큰은 이미 만료되어 있으면 이전 앱도 {@code LOGIN_REQUIRED}로 답하고(없을 때와 같음), 인증
 * 행은 만료 뒤 보관 기간({@code verify.code.retention})이 지나 인증 표로도 쓸 수 없다. 묶음 하나는 앱 DB 문장 제한({@code
 * app.db.statement-timeout}) 안에서 돌고, 한 번에 최대 {@code batch-size × max-batches}줄이다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    name = "app.auth.cleanup.enabled",
    havingValue = "true",
    matchIfMissing = true)
class AuthCleanupPoller {

  private static final Logger log = LoggerFactory.getLogger(AuthCleanupPoller.class);

  private final PhoneVerificationCleanup verifications;
  private final RefreshTokenCleanup refreshTokens;

  @Scheduled(
      initialDelayString = "${app.auth.cleanup.initial-delay-ms:60000}",
      fixedDelayString = "${app.auth.cleanup.interval-ms:3600000}")
  void purge() {
    try {
      verifications.purge();
    } catch (RuntimeException e) {
      log.error("만료된 휴대폰 인증 행 정리 실패: error={}", e.getClass().getName());
    }
    try {
      refreshTokens.purgeExpired();
    } catch (RuntimeException e) {
      log.error("만료된 리프레시 토큰 정리 실패: error={}", e.getClass().getName());
    }
  }
}
