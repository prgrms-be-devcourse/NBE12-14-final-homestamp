package com.chilsuitjo.back.notification.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 사진 파일 삭제 작업자를 주기적으로 부른다(06 PHO-5b). 기본은 꺼 둔다({@code app.photo-erase.worker.enabled}, local·test).
 * prod는 {@code application.yml} prod 구역에서 켠다.
 *
 * <p>긴급 중단은 {@code app.photo-erase.worker.paused=true}다(#618). {@code prod}는 켜진({@code
 * enabled=true}) 채로만 시작하므로({@link S3DeleteWorkerGuard}) 끄는 대신 멈춘다. 멈춘 동안 줄은 대기로 남고(가져가지 않음) 풀면 이어서
 * 지운다. 멈춤은 {@link S3DeleteWorkerOffWarning}의 error 로그·지표로 드러난다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.photo-erase.worker.enabled", havingValue = "true")
public class S3DeletePoller {

  private final S3DeleteWorker worker;

  @Value("${app.photo-erase.worker.paused:false}")
  private boolean paused;

  @Scheduled(
      initialDelayString = "${app.photo-erase.worker.interval-ms:60000}",
      fixedDelayString = "${app.photo-erase.worker.interval-ms:60000}")
  void poll() {
    if (paused) {
      return;
    }
    worker.runOnce();
  }
}
