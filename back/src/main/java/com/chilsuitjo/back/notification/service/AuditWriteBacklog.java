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
 * 삭제 기록 옮겨 쓰기가 밀렸는지 보는 지표(#775 8번). 태그·키·ID 없이 수만 둔다. 작업자가 꺼져 있어도 남는다(지금 쌓이는 줄도 보임).
 *
 * <ul>
 *   <li>{@code homestamp.audit.write.overdue}: 생긴 지 {@code app.audit-write.overdue-after}(제안 1시간)가
 *       지났는데 아직 끝나지 않은 줄
 *   <li>{@code homestamp.audit.write.oldest.open.seconds}: 끝나지 않은 줄 가운데 가장 오래된 줄의 나이(초, 없으면 0). DB를
 *       복원하면 아직 옮겨 쓰지 못한 삭제는 복원 DB에도 운영 버킷에도 없어 다시 적용할 수 없다(04 8장 복구 ②). 이 창을 보는 값이다
 *   <li>{@code homestamp.audit.write.exists}: 같은 키의 파일이 있어(412) 운영 확인을 기다리는 줄. 다른 실패와 섞지 않는다
 * </ul>
 *
 * 경보 기준은 정해지지 않았다. 읽을 때마다 센다.
 */
@Component
public class AuditWriteBacklog {

  private static final Logger log = LoggerFactory.getLogger(AuditWriteBacklog.class);

  AuditWriteBacklog(
      AuditWriteOutbox writes,
      MeterRegistry meters,
      Clock clock,
      @Value("${app.audit-write.overdue-after:1h}") Duration overdueAfter) {
    if (overdueAfter == null || overdueAfter.isNegative() || overdueAfter.isZero()) {
      throw new IllegalArgumentException("app.audit-write.overdue-after는 0보다 커야 해요");
    }
    gauge(
        meters,
        "homestamp.audit.write.overdue",
        () -> writes.countOverdue(clock.instant().minus(overdueAfter)));
    gauge(
        meters,
        "homestamp.audit.write.oldest.open.seconds",
        () ->
            writes
                .oldestOpenCreatedAt()
                .map(at -> Math.max(0, Duration.between(at, clock.instant()).toSeconds()))
                .orElse(0L));
    gauge(meters, "homestamp.audit.write.exists", writes::countExists);
  }

  private static void gauge(MeterRegistry meters, String name, LongSupplier count) {
    Gauge.builder(name, () -> read(name, count)).register(meters);
  }

  private static double read(String name, LongSupplier count) {
    try {
      return count.getAsLong();
    } catch (RuntimeException e) {
      log.warn("삭제 기록 옮겨 쓰기 지표를 읽지 못함: metric={}, error={}", name, e.getClass().getSimpleName());
      return Double.NaN;
    }
  }
}
