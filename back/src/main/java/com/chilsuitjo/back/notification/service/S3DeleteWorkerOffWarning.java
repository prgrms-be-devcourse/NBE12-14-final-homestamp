package com.chilsuitjo.back.notification.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 사진 지우기(06 PHO-5)는 켜고 끄는 설정 없이 열려 있는데 파일 삭제 작업자가 돌지 않으면 알린다. 그러면 사용자가 지운 사진의 원본·썸네일이 S3에
 * 남는다(#618). 사진 버킷이 있을 때(사진 저장소 구현이 있을 때)만 문제다: local·test는 버킷이 없어 알리지 않는다.
 *
 * <p>돌지 않음은 꺼짐({@code app.photo-erase.worker.enabled}이 {@code true}가 아님)과 긴급 멈춤({@code
 * app.photo-erase.worker.paused=true}) 둘이다. {@code prod}는 꺼진 채로 시작하지 않으므로({@link
 * S3DeleteWorkerGuard}) prod에서 볼 수 있는 것은 멈춤뿐이다. 켜질 때 error 로그 한 줄과 지표 {@code
 * homestamp.photo.erase.worker.off}(1)를 남긴다. 운영 배포 뒤 이 값이 0인지 본다(런북 {@code DB-보관-삭제.md} "사진 파일
 * 삭제").
 */
@Component
class S3DeleteWorkerOffWarning {

  private static final Logger log = LoggerFactory.getLogger(S3DeleteWorkerOffWarning.class);

  private final boolean off;
  private final boolean paused;

  S3DeleteWorkerOffWarning(
      ObjectProvider<ErasedPhotoFiles> files,
      MeterRegistry meters,
      @Value("${app.photo-erase.worker.enabled:false}") String enabled,
      @Value("${app.photo-erase.worker.paused:false}") boolean paused) {
    this.paused = paused;
    this.off = files.getIfAvailable() != null && (!"true".equals(enabled) || paused);
    Gauge.builder("homestamp.photo.erase.worker.off", () -> off ? 1 : 0).register(meters);
  }

  @EventListener(ApplicationReadyEvent.class)
  void warn() {
    if (!off) {
      return;
    }
    if (paused) {
      log.error("사진 파일 삭제 작업자가 멈춰 있음(app.photo-erase.worker.paused): 지운 사진 파일이 S3에 남음, 줄은 대기로 보존");
    } else {
      log.error(
          "사진 파일 삭제 작업자가 꺼져 있음(app.photo-erase.worker.enabled): 사용자가 지운 사진 파일이 S3에 남음, 배포 전 확인");
    }
  }
}
