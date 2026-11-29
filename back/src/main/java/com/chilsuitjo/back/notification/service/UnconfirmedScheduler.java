package com.chilsuitjo.back.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 미확인 작업자를 간격마다 돌린다(K-11). 켤 때만 뜬다({@code app.wait.unconfirmed-worker.enabled}, 운영 꺼짐). */
@Component
@ConditionalOnProperty(name = "app.wait.unconfirmed-worker.enabled", havingValue = "true")
public class UnconfirmedScheduler {

  private static final Logger log = LoggerFactory.getLogger(UnconfirmedScheduler.class);

  private final UnconfirmedWorker worker;
  private final int pageSize;

  public UnconfirmedScheduler(
      UnconfirmedWorker worker,
      @Value("${app.wait.unconfirmed-worker.page-size:100}") int pageSize) {
    if (pageSize < 1) {
      throw new IllegalArgumentException("app.wait.unconfirmed-worker.page-size는 1 이상이어야 해요");
    }
    this.worker = worker;
    this.pageSize = pageSize;
  }

  @Scheduled(
      initialDelayString = "${app.wait.unconfirmed-worker.initial-delay-ms:5000}",
      fixedDelayString = "${app.wait.unconfirmed-worker.interval-ms:60000}")
  void poll() {
    try {
      worker.runOnce(pageSize);
    } catch (RuntimeException e) {
      log.error("미확인 작업자 실행 실패: error={}", e.getClass().getName());
    }
  }
}
