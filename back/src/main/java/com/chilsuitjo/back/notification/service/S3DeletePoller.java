package com.chilsuitjo.back.notification.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 사진 파일 삭제 작업자를 주기적으로 부른다(06 PHO-5b). 기본은 꺼 둔다({@code app.photo-erase.worker.enabled}). 운영에서 켜는 것은
 * 따로 정한다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.photo-erase.worker.enabled", havingValue = "true")
public class S3DeletePoller {

  private final S3DeleteWorker worker;

  @Scheduled(
      initialDelayString = "${app.photo-erase.worker.interval-ms:60000}",
      fixedDelayString = "${app.photo-erase.worker.interval-ms:60000}")
  void poll() {
    worker.runOnce();
  }
}
