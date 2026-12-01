package com.chilsuitjo.back.notification.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 삭제 기록 옮겨 쓰기 작업자를 주기적으로 부른다(#775 8번). 기본은 꺼 둔다({@code app.audit-write.worker.enabled}). prod도 아직
 * 켜지 않는다: 운영 버킷의 덮어쓰기 거부 정책과 412 확인 절차가 정해진 뒤 따로 켠다. 꺼져 있어도 줄은 대기로 남고 지표({@link
 * AuditWriteBacklog})로 보인다. 켜도 운영 버킷 이름({@code app.audit-write.bucket})이 없으면 아무것도 하지 않는다.
 *
 * <p>실제 탈퇴 파기(#775 2·7번)를 켜는 조건이 아니다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.audit-write.worker.enabled", havingValue = "true")
public class AuditWritePoller {

  private final AuditWriteWorker worker;

  @Scheduled(
      initialDelayString = "${app.audit-write.worker.interval-ms:60000}",
      fixedDelayString = "${app.audit-write.worker.interval-ms:60000}")
  void poll() {
    worker.runOnce();
  }
}
