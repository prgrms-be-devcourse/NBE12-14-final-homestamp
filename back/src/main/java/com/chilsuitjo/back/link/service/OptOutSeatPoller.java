package com.chilsuitjo.back.link.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 다른 호실 자리 비우기 작업자를 주기적으로 돌린다(#754). 기본은 꺼 두고(local·test) prod 구역에서 켠다. */
@Component
@ConditionalOnProperty(name = "app.opt-out-seat.worker.enabled", havingValue = "true")
public class OptOutSeatPoller {

  private final OptOutSeatWorker worker;

  public OptOutSeatPoller(OptOutSeatWorker worker) {
    this.worker = worker;
  }

  @Scheduled(
      initialDelayString = "${app.opt-out-seat.worker.interval-ms:30000}",
      fixedDelayString = "${app.opt-out-seat.worker.interval-ms:30000}")
  void poll() {
    worker.runOnce();
  }
}
