package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.NoticeRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 전달 결과 조회가 밀렸는지 보는 지표(#370 Q10 A 7273068871). 결과 조회가 멈추거나 업체 조회가 계속 실패하면 보낸 문자가 전달 확인 기한(3일)에 한꺼번에
 * 실패가 되어 "문자가 가지 않음"(03 1-1 ⑤)이 한꺼번에 열린다. 그 전에 운영자가 알게 한다. 태그·번호·ID 없이 수만 둔다.
 *
 * <ul>
 *   <li>{@code homestamp.delivery.poll.overdue}: 보낸(SENT) 통지 가운데 다음 조회 시각이 {@code
 *       app.delivery.poller.overdue-after}(기본 10분)보다 더 지난 것. 작업자가 돌면 가져갈 때 다음 시각을 옮겨 0에 가깝다. 작업자가
 *       꺼져 있어도 남는다(그때도 늘어남)
 *   <li>{@code homestamp.delivery.poll.failed}({@code step=begin|query|record}): 가져간 뒤 조회 시작 기록·업체
 *       조회·결과 저장이 실패한 횟수({@link DeliveryResultPoller}). 가져갈 때 다음 조회 시각은 이미 옮겨지므로 위 지표로는 보이지 않는다
 * </ul>
 *
 * <p>보이지 않는 것: 업체가 정상으로 답하면서 계속 결과 없음을 주는 경우(기한에 실패, 지금 계약대로). 전달 확인 기한이 없는 이전 줄은 작업자가 가져가지 않아 밀림으로
 * 세지 않는다({@code countSentWithoutDeliveryCheckDue}가 따로 셈).
 *
 * <p>경보 기준(얼마 동안 몇 이상)은 운영에서 정한다. 이 지표로 앱이 스스로 보류하거나 다시 보내지 않는다(#588).
 */
@Component
public class DeliveryPollBacklog {

  static final String OVERDUE = "homestamp.delivery.poll.overdue";
  static final String FAILED = "homestamp.delivery.poll.failed";
  private static final Logger log = LoggerFactory.getLogger(DeliveryPollBacklog.class);

  public DeliveryPollBacklog(
      NoticeRepository notices,
      MeterRegistry meters,
      Clock clock,
      @Value("${app.delivery.poller.overdue-after:10m}") Duration overdueAfter) {
    if (overdueAfter == null || overdueAfter.isNegative() || overdueAfter.isZero()) {
      throw new IllegalArgumentException("app.delivery.poller.overdue-after는 0보다 커야 해요");
    }
    Gauge.builder(OVERDUE, () -> read(notices, clock, overdueAfter)).register(meters);
  }

  private static double read(NoticeRepository notices, Clock clock, Duration overdueAfter) {
    try {
      return notices.countPollOverdue(clock.instant().minus(overdueAfter));
    } catch (RuntimeException e) {
      log.warn("전달 결과 조회 밀림 지표를 읽지 못함: error={}", e.getClass().getSimpleName());
      return Double.NaN;
    }
  }
}
