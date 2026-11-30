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
 * 사진 파일 삭제가 밀렸는지 보는 지표(06 PHO-5b). 태그·키·ID 없이 수만 둔다. 작업자가 꺼져 있어도 남는다.
 *
 * <ul>
 *   <li>{@code homestamp.photo.erase.overdue}: 생긴 지 {@code app.photo-erase.overdue-after}(제안 24시간,
 *       #554)가 지났는데 아직 끝나지 않은 줄
 *   <li>{@code homestamp.photo.erase.failed}: 지울 키를 몰라 실패로 둔 줄(손으로 확인)
 * </ul>
 *
 * 경보 기준은 정해지지 않았다(#554). 읽을 때마다 수를 센다.
 */
@Component
public class S3DeleteBacklog {

  private static final Logger log = LoggerFactory.getLogger(S3DeleteBacklog.class);

  S3DeleteBacklog(
      S3DeleteOutbox deletes,
      MeterRegistry meters,
      Clock clock,
      @Value("${app.photo-erase.overdue-after:24h}") Duration overdueAfter) {
    if (overdueAfter == null || overdueAfter.isNegative() || overdueAfter.isZero()) {
      throw new IllegalArgumentException("app.photo-erase.overdue-after는 0보다 커야 해요");
    }
    gauge(
        meters,
        "homestamp.photo.erase.overdue",
        () -> deletes.countOverdue(clock.instant().minus(overdueAfter)));
    gauge(meters, "homestamp.photo.erase.failed", deletes::countFailed);
  }

  private static void gauge(MeterRegistry meters, String name, LongSupplier count) {
    Gauge.builder(name, () -> read(name, count)).register(meters);
  }

  private static double read(String name, LongSupplier count) {
    try {
      return count.getAsLong();
    } catch (RuntimeException e) {
      log.warn("사진 파일 삭제 지표를 읽지 못함: metric={}, error={}", name, e.getClass().getSimpleName());
      return Double.NaN;
    }
  }
}
