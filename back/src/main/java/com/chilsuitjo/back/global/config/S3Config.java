package com.chilsuitjo.back.global.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * 사진 저장소와 업로드 서명에서 사용할 S3 클라이언트를 등록한다. 사진 버킷이 없으면(local·test) 만들지 않는다.
 *
 * <p>호출마다 시간 제한을 둔다(시도 하나 {@code photo.s3.api-call-attempt-timeout}, 다시 시도까지 합친 호출 하나 {@code
 * photo.s3.api-call-timeout}). 고아 사진 sweep은 지우는 중({@code SENDING})으로 가져간 줄을 {@code
 * app.outbox.recovery.stale-after}가 지나면 다른 작업자가 다시 가져가므로, 키마다 지우기 직전에 가져간 지 그 절반이 안 됐을 때만
 * 지운다(#541). 그래서 호출 하나가 절반보다 짧아야 다시 가져간 뒤에 앞선 작업자의 지우기가 늦게 닿지 않는다. 아니면 앱이 시작하지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnPhotoBucket
public class S3Config {

  @Bean
  S3Client s3Client(
      @Value("${photo.s3.region}") String region,
      @Value("${photo.s3.api-call-timeout:30s}") Duration apiCallTimeout,
      @Value("${photo.s3.api-call-attempt-timeout:10s}") Duration attemptTimeout,
      @Value("${app.outbox.recovery.stale-after:10m}") Duration staleAfter) {
    // AWS SDK의 기본 자격 증명 체인이 로컬 환경변수·프로필이나 운영 EC2 역할을 사용한다.
    return S3Client.builder()
        .region(Region.of(region))
        .overrideConfiguration(timeouts(apiCallTimeout, attemptTimeout, staleAfter))
        .build();
  }

  /** 호출 시간 제한. 시도 하나 ≤ 호출 하나 < {@code stale-after}의 절반이어야 한다. */
  static ClientOverrideConfiguration timeouts(
      Duration apiCallTimeout, Duration attemptTimeout, Duration staleAfter) {
    if (attemptTimeout.isNegative()
        || attemptTimeout.isZero()
        || attemptTimeout.compareTo(apiCallTimeout) > 0) {
      throw new IllegalStateException(
          "photo.s3.api-call-attempt-timeout은 0보다 크고 photo.s3.api-call-timeout 이하여야 해요");
    }
    if (apiCallTimeout.compareTo(staleAfter.dividedBy(2)) >= 0) {
      throw new IllegalStateException(
          "photo.s3.api-call-timeout은 app.outbox.recovery.stale-after의 절반보다 짧아야 해요(고아 사진 지우기, #541)");
    }
    return ClientOverrideConfiguration.builder()
        .apiCallAttemptTimeout(attemptTimeout)
        .apiCallTimeout(apiCallTimeout)
        .build();
  }
}
