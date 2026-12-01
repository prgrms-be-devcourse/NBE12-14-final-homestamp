package com.chilsuitjo.back.notification.service;

import java.time.Instant;
import java.util.function.Supplier;

/**
 * 다른 패키지의 시험이 고아 사진 확인 작업자를 실제 구현과 손으로 옮기는 시계로 돌리게 한다(photo의 {@code PhotoOrphanSweepTest}, #554).
 * 시험 코드에만 있다.
 */
public final class OrphanCheckWorkerAccess {

  private OrphanCheckWorkerAccess() {}

  public static OrphanCheckWorker.Result runOnce(
      OrphanCheckWorker worker, OrphanPhotoFiles files, Supplier<Instant> now) {
    return worker.runOnce(files, now);
  }

  public static void clearStoreBackoff(OrphanCheckWorker worker) {
    worker.clearStoreBackoff();
  }
}
