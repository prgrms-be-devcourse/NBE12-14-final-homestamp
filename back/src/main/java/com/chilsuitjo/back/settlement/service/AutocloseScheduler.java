package com.chilsuitjo.back.settlement.service;

import java.time.Duration;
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
      @Value("${app.settlement.autoclose-worker.page-size:100}") int pageSize,
      @Value("${app.notification.ttl:30d}") Duration noticeTtl) {
    // 작업자를 켤 때만 본다(꺼 둔 판은 알림 만료 설정과 상관없이 뜬다, #811 A 리뷰)
    requireNoticeTtl(noticeTtl);
    if (pageSize < 1) {
      throw new IllegalArgumentException("app.settlement.autoclose-worker.page-size는 1 이상이어야 해요");
    }
    this.worker = worker;
    this.pageSize = pageSize;
  }

  /**
   * 예고의 한 번만 키는 알림 줄이 남아 있는 동안만 막는다. 줄이 가장 긴 차례 창보다 먼저 만료되면 같은 예고가 다시 가므로, 그런 설정으로는 작업자를 켜지 않는다.
   */
  static void requireNoticeTtl(Duration noticeTtl) {
    Duration window = AutocloseWorker.LONGEST_NOTICE_WINDOW;
    if (noticeTtl == null || noticeTtl.compareTo(window) < 0) {
      throw new IllegalArgumentException(
          "app.notification.ttl은 자동 마감 예고 차례 창(" + window.toDays() + "일) 이상이어야 해요");
    }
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
