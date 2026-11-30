package com.chilsuitjo.back.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 멈춘 문자 줄 맞추기를 켜질 때와 일정 간격으로 돌린다(OPS-1, 04 "켜질 때 따라잡기"). 기본은 켬이다: 문자가 꺼져 있으면({@code disabled}) 멈춘
 * 줄이 생기지 않아 할 일이 없고, 문자를 켜면 바로 필요하다. 테스트 클래스패스에서만 끈다(다른 테스트가 일부러 남긴 {@code SENDING} 줄을 바꾸지 않게).
 */
@Component
@ConditionalOnProperty(
    name = "app.outbox.recovery.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class SendingRecoveryScheduler {

  private static final Logger log = LoggerFactory.getLogger(SendingRecoveryScheduler.class);

  private final SendingRecovery recovery;
  private final int batchSize;

  public SendingRecoveryScheduler(
      SendingRecovery recovery, @Value("${app.outbox.recovery.batch-size:100}") int batchSize) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("app.outbox.recovery.batch-size는 1 이상이어야 해요");
    }
    this.recovery = recovery;
    this.batchSize = batchSize;
  }

  @Scheduled(
      initialDelayString = "${app.outbox.recovery.initial-delay-ms:10000}",
      fixedDelayString = "${app.outbox.recovery.interval-ms:300000}")
  void recover() {
    int processed;
    do {
      try {
        processed = recovery.runOnce(batchSize);
      } catch (RuntimeException e) {
        log.error("멈춘 문자 줄 맞추기 실패: error={}", e.getClass().getName());
        return;
      }
    } while (processed == batchSize);
  }
}
