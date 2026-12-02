package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 로그인 동시 처리 제한(#833 B): 동시 수·대기 수·대기 시간 상한과 넘을 때의 거절. */
class LoginGateTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private LoginGate gate(int max, int queue, Duration wait) {
    return new LoginGate(max, queue, wait, meters);
  }

  @Test
  void 자리가_있으면_바로_실행하고_결과를_돌려준다() {
    assertThat(gate(1, 0, Duration.ZERO).run(() -> "ok")).isEqualTo("ok");
  }

  @Test
  void 대기_자리도_없으면_기다리지_않고_SERVER_BUSY와_Retry_After() throws Exception {
    LoginGate gate = gate(1, 0, Duration.ofSeconds(5));
    try (Holder held = Holder.hold(gate)) {
      long started = System.nanoTime();
      assertBusy(() -> gate.run(() -> "never"));
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
    }
    assertThat(meters.counter("login.gate.rejected", "reason", "queue-full").count()).isEqualTo(1);
  }

  @Test
  void 대기_시간을_넘기면_SERVER_BUSY() throws Exception {
    LoginGate gate = gate(1, 1, Duration.ofMillis(200));
    try (Holder held = Holder.hold(gate)) {
      long started = System.nanoTime();
      assertBusy(() -> gate.run(() -> "never"));
      assertThat(Duration.ofNanos(System.nanoTime() - started))
          .isBetween(Duration.ofMillis(150), Duration.ofSeconds(2));
    }
    assertThat(meters.counter("login.gate.rejected", "reason", "wait-timeout").count())
        .isEqualTo(1);
  }

  @Test
  void 기다리는_동안_자리가_나면_실행한다() throws Exception {
    LoginGate gate = gate(1, 1, Duration.ofSeconds(5));
    Holder held = Holder.hold(gate);
    CompletableFuture<String> waiter = CompletableFuture.supplyAsync(() -> gate.run(() -> "ok"));
    awaitWaiting(gate, 1);
    held.close();
    assertThat(waiter.get(5, TimeUnit.SECONDS)).isEqualTo("ok");
    assertThat(gate.waiting()).isZero();
  }

  @Test
  void 실행이_예외로_끝나도_자리를_돌려준다() {
    LoginGate gate = gate(1, 0, Duration.ZERO);
    assertThatThrownBy(() ->
            gate.run(() -> {
              throw new BusinessException(ErrorCode.LOGIN_FAILED);
            }))
        .isInstanceOf(BusinessException.class);
    assertThat(gate.run(() -> "again")).isEqualTo("again");
  }

  @Test
  void 설정값이_범위를_벗어나면_띄우지_않는다() {
    assertThatThrownBy(() -> gate(0, 0, Duration.ZERO)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> gate(1, -1, Duration.ZERO)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> gate(1, 0, Duration.ofMillis(-1)))
        .isInstanceOf(IllegalStateException.class);
  }

  private static void assertBusy(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.errorCode()).isEqualTo(ErrorCode.SERVER_BUSY);
              assertThat(e.retryAfter()).contains(LoginGate.RETRY_AFTER);
            });
  }

  private static void awaitWaiting(LoginGate gate, int n) throws InterruptedException {
    for (int i = 0; i < 200 && gate.waiting() < n; i++) {
      Thread.sleep(10);
    }
    assertThat(gate.waiting()).isEqualTo(n);
  }

  /** 다른 스레드에서 자리 하나를 쥐고 있다가 닫으면 돌려준다. */
  private record Holder(CountDownLatch release, CompletableFuture<Void> done)
      implements AutoCloseable {

    static Holder hold(LoginGate gate) throws InterruptedException {
      CountDownLatch entered = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      CompletableFuture<Void> done =
          CompletableFuture.runAsync(() ->
              gate.run(() -> {
                entered.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                return null;
              }));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      return new Holder(release, done);
    }

    @Override
    public void close() throws Exception {
      release.countDown();
      done.get(5, TimeUnit.SECONDS);
    }
  }
}
