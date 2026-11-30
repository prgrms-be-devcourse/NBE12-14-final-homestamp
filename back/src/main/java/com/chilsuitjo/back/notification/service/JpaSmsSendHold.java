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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link SmsSendHold}의 DB 구현({@code state.sms_send_hold}). 블루/그린 두 앱이 같은 줄을 본다. 지표 {@code
 * homestamp.sms.send.hold}(보류 중 1)와 {@code homestamp.sms.send.hold.read.failed}(상태를 못 읽어 보류로 본 횟수)를
 * 남긴다. 번호·업체 응답 원문은 남기지 않는다.
 *
 * <p>푸는 것은 운영자가 배포가 끝난 뒤 일회성 명령으로만 한다({@link SmsHoldCommand}). 앱은 스스로 풀지 않는다.
 *
 * <p>설정 오류로 보류를 시작하려다 저장하지 못하면 전체 보류가 걸린 것으로 치지 않는다. 대신 <b>이 앱만</b> 저장될 때까지 보류로 보고({@link #isHeld}가
 * 참, 아웃박스·인증 문자 모두) 볼 때마다 다시 저장한다. 그래서 같은 설정 오류로 이 앱이 업체를 거듭 부르지 않는다. 다른 앱은 업체에서 같은 오류를 한 번 받고 스스로
 * 시작한다. 앱을 다시 띄우면 이 기억은 사라져 한 번 더 업체를 부른 뒤 다시 시작한다. 지표 {@code homestamp.sms.send.hold.unsaved}(1이면
 * 저장 못 한 채 이 앱만 멈춤)와 {@code homestamp.sms.send.hold.start.failed}를 남긴다.
 */
@Service
public class JpaSmsSendHold implements SmsSendHold {

  /** 보류 이유(V33 CHECK와 같음). 업체가 운영 설정 오류로 거절함, 운영자가 손으로 시작함({@link SmsHoldCommand}). */
  public enum Reason {
    PROVIDER_CONFIG,
    MANUAL
  }

  private static final Logger log = LoggerFactory.getLogger(JpaSmsSendHold.class);

  private final SmsSendHoldRepository holds;
  private final Clock clock;
  private final TransactionTemplate transaction;
  private final Counter readFailed;
  private final Counter startFailed;

  /** 설정 오류 보류를 저장하지 못했다. 저장될 때까지 이 앱은 보류로 본다. */
  private volatile boolean unsavedProviderConfig;

  public JpaSmsSendHold(
      SmsSendHoldRepository holds,
      Clock clock,
      MeterRegistry meters,
      PlatformTransactionManager transactionManager) {
    this.holds = holds;
    this.clock = clock;
    this.transaction = new TransactionTemplate(transactionManager);
    // 늘 따로 커밋한다: 부르는 쪽 트랜잭션에 합류하면 저장 실패가 그 트랜잭션을 롤백 전용으로 만든다
    this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readFailed = meters.counter("homestamp.sms.send.hold.read.failed");
    this.startFailed = meters.counter("homestamp.sms.send.hold.start.failed");
    // 지표는 읽기만 한다(다시 저장은 작업자·인증 문자 경로의 isHeld에서만). DB 장애 때 수집이 막히지 않게
    Gauge.builder(
            "homestamp.sms.send.hold", this, h -> h.unsavedProviderConfig || h.readActive() ? 1 : 0)
        .register(meters);
    Gauge.builder("homestamp.sms.send.hold.unsaved", this, h -> h.unsavedProviderConfig ? 1 : 0)
        .register(meters);
  }

  private boolean readActive() {
    try {
      return holds.existsActive();
    } catch (RuntimeException e) {
      return true;
    }
  }

  /** 트랜잭션 밖에서 부른다(지금 부르는 곳은 모두 밖). 안에서 DB 오류를 삼키면 그 트랜잭션은 중단 상태로 남는다. */
  @Override
  public boolean isHeld() {
    if (unsavedProviderConfig) {
      // 저장 못 한 설정 오류 보류: 다시 저장해 본다. 되든 안 되든 이 앱은 보류다
      saveProviderConfig();
      return true;
    }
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

  /** 저장하지 못해도 예외를 내지 않는다. 이 앱은 저장될 때까지 보류로 본다(클래스 설명). */
  @Override
  public void startForProviderConfig() {
    unsavedProviderConfig = true;
    saveProviderConfig();
  }

  private void saveProviderConfig() {
    try {
      start(Reason.PROVIDER_CONFIG);
      unsavedProviderConfig = false;
    } catch (RuntimeException e) {
      startFailed.increment();
      log.error("설정 오류 전체 문자 보류를 저장하지 못함(이 앱만 멈추고 다시 저장 시도): error={}", e.getClass().getName());
    }
  }

  /**
   * 보류를 시작한다. 이미 보류 중이면 아무것도 하지 않는다. 부르는 쪽 트랜잭션과 따로 새 트랜잭션으로 커밋한다.
   *
   * @return 이번에 시작했으면 참
   */
  public boolean start(Reason reason) {
    Objects.requireNonNull(reason);
    // 같은 클래스 안에서도 부르므로(saveProviderConfig) 프록시 대신 직접 연다
    boolean started =
        Boolean.TRUE.equals(
            transaction.execute(s -> holds.startIfNoneActive(reason.name(), clock.instant()) == 1));
    if (started) {
      log.error("전체 신규 문자 보류 시작: reason={} (운영자가 풀 때까지 새 문자를 보내지 않음)", reason);
    }
    return started;
  }
}
