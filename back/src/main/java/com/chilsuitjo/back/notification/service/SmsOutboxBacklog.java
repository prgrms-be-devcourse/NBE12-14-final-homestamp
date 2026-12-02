package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.OutboxRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 문자 아웃박스가 밀렸는지 보는 지표(04 11장 "장애 알림" ① 아웃박스 적체). 태그·번호·ID 없이 수만 둔다. 작업자가 꺼져 있어도 남는다(그때도 늘어남).
 *
 * <ul>
 *   <li>{@code homestamp.sms.outbox.due}: 보낼 시각이 지났는데 아직 꺼내지 않은 대기({@code PENDING}) 문자 줄. 밤 보류·하루
 *       한도로 미룬 줄은 보낼 시각이 오기 전까지 세지 않는다(밀린 것이 아니라 미룬 것)
 *   <li>{@code homestamp.sms.outbox.oldest.due.seconds}: 그 가운데 보낼 시각이 가장 이른 줄이 기다린 시간(초, 없으면 0)
 * </ul>
 *
 * <p>작업자가 도는 동안에도 한 판 간격(기본 5초)만큼은 늘 남는다. 경보 기준(얼마 동안 몇 이상)은 부하 시험 뒤 정한다(04 11장). 이 지표로 앱이 스스로
 * 보류하거나 다시 보내지 않는다.
 */
@Component
public class SmsOutboxBacklog {

  static final String DUE = "homestamp.sms.outbox.due";
  static final String OLDEST_DUE_SECONDS = "homestamp.sms.outbox.oldest.due.seconds";
  private static final Logger log = LoggerFactory.getLogger(SmsOutboxBacklog.class);

  SmsOutboxBacklog(OutboxRepository outbox, MeterRegistry meters, Clock clock) {
    gauge(meters, DUE, () -> outbox.countDueSms(clock.instant()));
    gauge(
        meters,
        OLDEST_DUE_SECONDS,
        () -> {
          Long waited = outbox.oldestDueSmsWaitSeconds(clock.instant());
          return waited == null ? 0 : Math.max(0, waited);
        });
  }

  private static void gauge(MeterRegistry meters, String name, LongSupplier count) {
    Gauge.builder(name, () -> read(name, count)).register(meters);
  }

  private static double read(String name, LongSupplier count) {
    try {
      return count.getAsLong();
    } catch (RuntimeException e) {
      log.warn("문자 아웃박스 적체 지표를 읽지 못함: metric={}, error={}", name, e.getClass().getSimpleName());
      return Double.NaN;
    }
  }
}
