package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 로그인 동시 처리 제한(#833 B). 비밀번호 확인(BCrypt, 약 50ms)은 CPU를 많이 써서, 로그인이 몰리면 2 vCPU 서버에서 다른 API까지 느려진다.
 * 동시에 확인하는 수를 {@code login.concurrency.max}로 묶고, 자리를 기다리는 요청 수({@code login.concurrency.queue})와
 * 기다리는 시간({@code login.concurrency.wait})에도 상한을 둔다. 넘으면 {@code 503 SERVER_BUSY} + {@code
 * Retry-After}로 바로 거절한다.
 *
 * <p>트랜잭션 밖에서 부른다. 기다리는 동안 DB 커넥션을 쥐지 않는다(회원 읽기는 자리를 얻은 뒤). 거절은 이메일을 보기 전에 하므로 가입 여부를 드러내지 않고, 로그인
 * 실패로 세지 않는다. IP별 요청 제한은 nginx가 맡는다(04 3-2).
 */
@Component
public class LoginGate {

  /** 거절할 때 알려 주는 다시 시도까지의 시간. 자리는 BCrypt 한 번(약 50ms)마다 나므로 짧게 둔다. */
  public static final Duration RETRY_AFTER = Duration.ofSeconds(1);

  private final Semaphore permits;
  private final int maxWaiting;
  private final Duration maxWait;
  private final AtomicInteger waiting = new AtomicInteger();
  private final Counter queueFull;
  private final Counter waitTimeout;

  public LoginGate(
      @Value("${login.concurrency.max}") int max,
      @Value("${login.concurrency.queue}") int maxWaiting,
      @Value("${login.concurrency.wait}") Duration maxWait,
      MeterRegistry meters) {
    if (max < 1) {
      throw new IllegalStateException("login.concurrency.max는 1 이상이어야 한다: " + max);
    }
    if (maxWaiting < 0) {
      throw new IllegalStateException("login.concurrency.queue는 0 이상이어야 한다: " + maxWaiting);
    }
    if (maxWait.isNegative()) {
      throw new IllegalStateException("login.concurrency.wait는 0 이상이어야 한다: " + maxWait);
    }
    // 먼저 온 요청이 먼저 자리를 얻게(늦게 온 요청이 앞질러 오래 기다린 요청만 시간 초과되지 않게)
    this.permits = new Semaphore(max, true);
    this.maxWaiting = maxWaiting;
    this.maxWait = maxWait;
    Gauge.builder("login.gate.waiting", waiting, AtomicInteger::get).register(meters);
    Gauge.builder("login.gate.in.use", permits, p -> max - p.availablePermits()).register(meters);
    this.queueFull = meters.counter("login.gate.rejected", "reason", "queue-full");
    this.waitTimeout = meters.counter("login.gate.rejected", "reason", "wait-timeout");
  }

  /**
   * 자리를 얻어 {@code work}를 실행하고 결과를 돌려준다. 자리는 끝나면(예외여도) 돌려준다.
   *
   * @throws BusinessException {@code SERVER_BUSY}(대기 자리가 찼거나 대기 시간을 넘김, {@code Retry-After} 1초)
   */
  public <T> T run(Supplier<T> work) {
    if (!permits.tryAcquire()) {
      awaitPermit();
    }
    try {
      return work.get();
    } finally {
      permits.release();
    }
  }

  /** 지금 자리를 기다리는 요청 수. */
  public int waiting() {
    return waiting.get();
  }

  private void awaitPermit() {
    if (waiting.incrementAndGet() > maxWaiting) {
      waiting.decrementAndGet();
      queueFull.increment();
      throw busy();
    }
    boolean acquired;
    try {
      acquired = permits.tryAcquire(maxWait.toNanos(), TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      acquired = false;
    } finally {
      waiting.decrementAndGet();
    }
    if (!acquired) {
      waitTimeout.increment();
      throw busy();
    }
  }

  private static BusinessException busy() {
    return new BusinessException(ErrorCode.SERVER_BUSY, RETRY_AFTER);
  }
}
