package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.SmsSendHoldRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link SmsSendHold}의 DB 구현({@code state.sms_send_hold}). 블루/그린 두 앱이 같은 줄을 본다. 지표 {@code
 * homestamp.sms.send.hold}(보류 중 1)와 {@code homestamp.sms.send.hold.read.failed}(상태를 못 읽어 보류로 본 횟수)를
 * 남긴다. 번호·업체 응답 원문은 남기지 않는다.
 *
 * <p>푸는 것은 운영자가 배포 설정으로만 한다({@link SmsSendHoldRelease}). 그래서 푸는 일은 PR 검토(두 사람)와 배포 기록을 거친다.
 */
@Service
public class JpaSmsSendHold implements SmsSendHold {

  /** 보류 이유. 지금은 업체가 운영 설정 오류로 거절한 것 하나다(V33 CHECK와 같음). */
  public enum Reason {
    PROVIDER_CONFIG
  }

  private static final Logger log = LoggerFactory.getLogger(JpaSmsSendHold.class);

  private final SmsSendHoldRepository holds;
  private final Clock clock;
  private final Counter readFailed;

  public JpaSmsSendHold(SmsSendHoldRepository holds, Clock clock, MeterRegistry meters) {
    this.holds = holds;
    this.clock = clock;
    this.readFailed = meters.counter("homestamp.sms.send.hold.read.failed");
    Gauge.builder("homestamp.sms.send.hold", this, h -> h.isHeld() ? 1 : 0).register(meters);
  }

  /** 트랜잭션 밖에서 부른다(지금 부르는 곳은 모두 밖). 안에서 DB 오류를 삼키면 그 트랜잭션은 중단 상태로 남는다. */
  @Override
  public boolean isHeld() {
    try {
      return holds.existsActive();
    } catch (RuntimeException e) {
      readFailed.increment();
      log.error("문자 보류 상태를 읽지 못해 보류로 봄: error={}", e.getClass().getName());
      return true;
    }
  }

  @Override
  public Duration heldBetween(Instant from, Instant to) {
    if (!from.isBefore(to)) {
      return Duration.ZERO;
    }
    return Duration.ofNanos(holds.heldMicrosBetween(from, to) * 1_000);
  }

  /**
   * 보류를 시작한다. 이미 보류 중이면 아무것도 하지 않는다. 부르는 쪽 트랜잭션이 있으면 그 안에서, 없으면 새로 연다.
   *
   * @return 이번에 시작했으면 참
   */
  @Transactional(propagation = Propagation.REQUIRED)
  public boolean start(Reason reason) {
    boolean started =
        holds.startIfNoneActive(Objects.requireNonNull(reason).name(), clock.instant()) == 1;
    if (started) {
      log.error("전체 신규 문자 보류 시작: reason={} (운영자가 풀 때까지 새 문자를 보내지 않음)", reason);
    }
    return started;
  }

  /** {@code before} 전에 시작한 보류를 푼다. 푼 수를 돌려준다. */
  @Transactional
  public int releaseStartedBefore(Instant before) {
    int released = holds.releaseStartedBefore(Objects.requireNonNull(before), clock.instant());
    if (released > 0) {
      log.warn("전체 신규 문자 보류 해제: 풀린 보류 {}건, 기준 시각 {}", released, before);
    }
    return released;
  }
}
