package com.chilsuitjo.back.notification.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 고아 사진 파일 확인 작업자를 주기적으로 부른다(OPS-2, #554). 기본은 꺼 둔다({@code app.orphan-check.worker.enabled}). 사진
 * 저장소 구현({@link OrphanPhotoFiles}, C)이 들어오고 #647 시험 버킷에서 확인한 뒤 운영에서 켜는 것은 따로 정한다(실제 팀원 사진을 쓰는 전체 내부
 * 시험 전, #699).
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.orphan-check.worker.enabled", havingValue = "true")
public class OrphanCheckPoller {

  private final OrphanCheckWorker worker;

  @Scheduled(
      initialDelayString = "${app.orphan-check.worker.interval-ms:60000}",
      fixedDelayString = "${app.orphan-check.worker.interval-ms:60000}")
  void poll() {
    worker.runOnce();
  }
}
