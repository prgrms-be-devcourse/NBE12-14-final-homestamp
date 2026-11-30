package com.chilsuitjo.back.notification.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 사진 지우기(06 PHO-5)는 켜고 끄는 설정 없이 열려 있는데 파일 삭제 작업자가 꺼져 있으면 알린다. 그러면 사용자가 지운 사진의 원본·썸네일이 S3에
 * 남는다(#618). 사진 버킷이 있을 때(사진 저장소 구현이 있을 때)만 문제다: local·test는 버킷이 없어 알리지 않는다.
 *
 * <p>{@code prod}에서는 이 상태로 시작하지 않는다({@link S3DeleteWorkerGuard}). 그 밖(버킷을 둔 local 등)에서는 켜질 때 error
 * 로그 한 줄과 지표 {@code homestamp.photo.erase.worker.off}(1)를 남긴다. 운영 배포 전에 이 값이 0인지 본다(런북 {@code
 * DB-보관-삭제.md} "사진 파일 삭제").
 */
@Component
@ConditionalOnProperty(
    name = "app.photo-erase.worker.enabled",
    havingValue = "false",
    matchIfMissing = true)
class S3DeleteWorkerOffWarning {

  private static final Logger log = LoggerFactory.getLogger(S3DeleteWorkerOffWarning.class);

  private final boolean photoStore;

  S3DeleteWorkerOffWarning(ObjectProvider<ErasedPhotoFiles> files, MeterRegistry meters) {
    this.photoStore = files.getIfAvailable() != null;
    Gauge.builder("homestamp.photo.erase.worker.off", () -> photoStore ? 1 : 0).register(meters);
  }

  @EventListener(ApplicationReadyEvent.class)
  void warn() {
    if (photoStore) {
      log.error(
          "사진 파일 삭제 작업자가 꺼져 있음(app.photo-erase.worker.enabled): 사용자가 지운 사진 파일이 S3에 남음, 배포 전 확인");
    }
  }
}
