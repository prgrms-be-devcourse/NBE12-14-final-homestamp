package com.chilsuitjo.back.repair.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 수리 건 서비스 숫자(04 11장 "서비스 숫자"). 태그·ID 없음. 켜질 때 0으로 만들어 둔다: 처음 생긴 카운터의 첫 표본이 이미 1이면 Prometheus의
 * {@code increase}가 그 한 건을 놓친다(#808 리뷰).
 */
@Component
class RepairMetrics {

  /** 새로 등록된 하자 수. pipeline이 커밋한 뒤에 세고, 같은 키로 다시 온 요청(replay)은 세지 않는다. */
  static final String REGISTERED = "homestamp.repair.registered";

  private static final Logger log = LoggerFactory.getLogger(RepairMetrics.class);

  private final Counter registered;

  RepairMetrics(MeterRegistry meters) {
    this.registered = Counter.builder(REGISTERED).description("새로 등록된 하자 수(커밋 뒤)").register(meters);
  }

  /**
   * 하자 하나가 새로 등록됐다. 등록은 이미 커밋됐으므로 지표가 실패해도 예외를 밖으로 내지 않는다: 내보내면 저장된 등록이 첫 요청에서만 500이 된다(06 4-0 "상태를
   * 바꾸는 요청", #808 리뷰).
   */
  void registered() {
    try {
      registered.increment();
    } catch (RuntimeException e) {
      log.warn("하자 등록 지표를 남기지 못함: error={}", e.getClass().getSimpleName());
    }
  }
}
