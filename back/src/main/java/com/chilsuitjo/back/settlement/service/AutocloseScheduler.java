package com.chilsuitjo.back.settlement.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 정산 자동 마감 작업자를 간격마다 돌린다(KEEP-2, #537). 켤 때만 뜬다({@code app.settlement.autoclose-worker.enabled}, 기본
 * 꺼짐). 켜질 때 한 번 돌아 꺼진 동안 지난 기한을 따라잡는다(04 "켜질 때 + 일정 간격").
 */
@Component
@ConditionalOnProperty(name = "app.settlement.autoclose-worker.enabled", havingValue = "true")
public class AutocloseScheduler {

  private static final Logger log = LoggerFactory.getLogger(AutocloseScheduler.class);

  private final AutocloseWorker worker;
  private final int pageSize;

  public AutocloseScheduler(
      AutocloseWorker worker,
      @Value("${app.settlement.autoclose-worker.page-size:100}") int pageSize) {
    if (pageSize < 1) {
      throw new IllegalArgumentException("app.settlement.autoclose-worker.page-size는 1 이상이어야 해요");
    }
    this.worker = worker;
    this.pageSize = pageSize;
  }

  @Scheduled(
      initialDelayString = "${app.settlement.autoclose-worker.initial-delay-ms:5000}",
      fixedDelayString = "${app.settlement.autoclose-worker.interval-ms:3600000}")
  void poll() {
    try {
      AutocloseWorker.RunResult result = worker.runOnce(pageSize);
      if (result.closed() > 0 || result.noticed() > 0) {
        log.info("자동 마감 작업: closed={}, noticed={}", result.closed(), result.noticed());
      }
    } catch (RuntimeException e) {
      log.error("자동 마감 작업자 실행 실패: error={}", e.getClass().getName());
    }
  }
}
