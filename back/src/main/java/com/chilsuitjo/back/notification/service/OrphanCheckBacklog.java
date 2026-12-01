package com.chilsuitjo.back.notification.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 고아 사진 파일 확인이 밀렸는지 보는 지표(OPS-2 켜기 조건, #699). 확인 작업자는 지우기가 계속 실패해도 줄을 끝내거나({@code DONE}) 포기하지
 * 않는다({@code FAILED}로 두지 않음): 카드 없는 개인정보 사진이 남으면 안 되기 때문이다. 그래서 계속 실패하는 줄의 상한은 이 지표로 경고하고 사람이 확인한다.
 * 태그·키·ID 없이 수만 둔다. 작업자가 꺼져 있어도 남는다({@link S3DeleteBacklog}와 같은 방식).
 *
 * <ul>
 *   <li>{@code homestamp.photo.orphan.check.overdue}: 생긴 지 {@code
 *       app.orphan-check.overdue-after}(제안 24시간, 확인 시각 1시간 뒤)가 지났는데 아직 끝나지 않은 줄
 *   <li>{@code homestamp.photo.orphan.check.failed}: 지울 키를 몰라 실패로 둔 줄(손으로 확인)
 * </ul>
 *
 * 경보 기준은 켜기 전에 정한다(#699 ③). 읽을 때마다 수를 센다.
 */
@Component
public class OrphanCheckBacklog {

  private static final Logger log = LoggerFactory.getLogger(OrphanCheckBacklog.class);

  OrphanCheckBacklog(
      OrphanCheckOutbox checks,
      MeterRegistry meters,
      Clock clock,
      @Value("${app.orphan-check.overdue-after:24h}") Duration overdueAfter) {
    if (overdueAfter == null || overdueAfter.isNegative() || overdueAfter.isZero()) {
      throw new IllegalArgumentException("app.orphan-check.overdue-after는 0보다 커야 해요");
    }
    gauge(
        meters,
        OrphanCheckWorker.METRIC + ".overdue",
        () -> checks.countOverdue(clock.instant().minus(overdueAfter)));
    gauge(meters, OrphanCheckWorker.METRIC + ".failed", checks::countFailed);
  }

  private static void gauge(MeterRegistry meters, String name, LongSupplier count) {
    Gauge.builder(name, () -> read(name, count)).register(meters);
  }

  private static double read(String name, LongSupplier count) {
    try {
      return count.getAsLong();
    } catch (RuntimeException e) {
      log.warn("고아 사진 확인 지표를 읽지 못함: metric={}, error={}", name, e.getClass().getSimpleName());
      return Double.NaN;
    }
  }
}
