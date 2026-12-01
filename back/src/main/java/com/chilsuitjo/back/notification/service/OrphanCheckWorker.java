package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.DueCheck;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 고아 사진 파일 확인 작업자(OPS-2, 05 불변식 17, #554). 사진을 {@code photos/}로 복사하기 전에 남긴 확인 줄({@link
 * OrphanCheckOutbox}) 가운데 카드 저장이 지우지 않은 줄만 돈다. 한 번 돌 때 줄마다:
 *
 * <ol>
 *   <li>한 트랜잭션: 시각이 된 줄 <b>하나</b>를 잠가 꺼내고({@code SKIP LOCKED}) 그 시각으로 지우는 중을 적어 커밋한다({@link
 *       OrphanCheckOutbox#lockDue}·{@link OrphanCheckOutbox#claim}). 줄마다 시각을 새로 읽는다: 여러 줄을 한 시각으로
 *       가져가면 뒤쪽 줄이 구현의 절반 확인에 걸린다(C #554 7298590886)
 *   <li>트랜잭션 밖: {@link OrphanPhotoFiles#sweep}(C)이 카드를 다시 보고 지운다
 *   <li>새 트랜잭션: 지웠거나({@code DELETED}) 카드가 있으면({@code KEPT}) 끝낸다({@link OrphanCheckOutbox#markDone}은
 *       시각·파일이 꺼낸 값과 같을 때만). 멈췄으면({@code STOPPED}) 줄을 지우는 중으로 둔다
 * </ol>
 *
 * <p><b>다시 시도.</b> 이 줄에는 대기로 되돌리기가 없다. 반쯤 지운 파일에 카드가 붙지 않게 지우는 중으로 남겨 두고, {@code
 * app.outbox.recovery.stale-after} 뒤 {@code lockDue}가 다시 꺼낸다(#541). 저장소 예외면 이번 판을 멈추고, 이어진
 * 실패만큼(1분부터 두 배, 1시간 상한) 이 앱의 판을 건너뛴다(공용 스케줄러를 저장소 제한 시간으로 막지 않게, {@link S3DeleteWorker}와 같음).
 *
 * <p><b>지우지 않는 것.</b> 확인 시각({@code orphan.check-after}, 1시간)이 안 된 줄은 {@code lockDue}가 꺼내지 않고, 카드를
 * 저장해 지워진 줄은 없으며, 다른 작업자가 잡은 줄은 건너뛴다. 지우기 직전의 카드 확인은 구현이 한다.
 *
 * <p>한 판은 {@code batch-size} 줄과 {@code run-budget} 중 먼저 닿는 쪽에서 새 줄을 꺼내지 않는다(예산은 최대 실행 시간이 아님,
 * {@link S3DeleteWorker}와 같음). 지표 {@code homestamp.photo.orphan.check}({@code result}:
 * deleted·kept·stopped·failed)만 남기고, 로그에는 줄 ID와 오류 종류만 둔다(키에는 호실 ID가 있다). 구현이 없으면(사진 버킷이 없는
 * local·test, C 구현 전) 아무것도 하지 않는다.
 */
@Service
public class OrphanCheckWorker {

  private static final Logger log = LoggerFactory.getLogger(OrphanCheckWorker.class);
  static final String METRIC = "homestamp.photo.orphan.check";

  private final OrphanCheckOutbox checks;
  private final ObjectProvider<OrphanPhotoFiles> files;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final MeterRegistry meters;
  private final int batchSize;
  private final Duration retry;
  private final Duration retryMax;
  private final Duration runBudget;

  /** 저장소 실패가 이어진 수와 그때까지 판을 건너뛸 시각(이 앱 메모리, 스케줄러 스레드 하나만 씀). */
  private int storeFailures;

  private Instant skipUntil = Instant.MIN;

  /** 구현 없이 켜졌다는 경고를 이미 남겼는지(앱마다 한 번). */
  private boolean warnedNoStore;

  OrphanCheckWorker(
      OrphanCheckOutbox checks,
      ObjectProvider<OrphanPhotoFiles> files,
      PlatformTransactionManager transactionManager,
      Clock clock,
      MeterRegistry meters,
      @Value("${app.orphan-check.worker.batch-size:50}") int batchSize,
      @Value("${app.orphan-check.worker.retry:1m}") Duration retry,
      @Value("${app.orphan-check.worker.retry-max:1h}") Duration retryMax,
      @Value("${app.orphan-check.worker.run-budget:10s}") Duration runBudget) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("app.orphan-check.worker.batch-size는 1 이상이어야 해요");
    }
    if (retry == null || retry.compareTo(Duration.ofSeconds(1)) < 0) {
      throw new IllegalArgumentException("app.orphan-check.worker.retry는 1초 이상이어야 해요");
    }
    if (retryMax == null || retryMax.compareTo(retry) < 0) {
      throw new IllegalArgumentException("app.orphan-check.worker.retry-max는 retry 이상이어야 해요");
    }
    if (runBudget == null || runBudget.isNegative() || runBudget.isZero()) {
      throw new IllegalArgumentException("app.orphan-check.worker.run-budget은 0보다 커야 해요");
    }
    this.checks = checks;
    this.files = files;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.meters = meters;
    this.batchSize = batchSize;
    this.retry = retry;
    this.retryMax = retryMax;
    this.runBudget = runBudget;
  }

  /** 결과 수. */
  public record Result(int deleted, int kept, int stopped, int failed) {}

  /**
   * 한 번 돈다. 구현이 없으면 아무것도 하지 않는다. 작업자를 켰는데(이 메서드는 켜졌을 때만 {@link OrphanCheckPoller}가 부름) 구현이 없으면 사진
   * 버킷 설정이 빠진 것이라 고아 파일이 지워지지 않는다. 조용히 지나가지 않게 처음 한 번 경고를 남긴다.
   */
  public Result runOnce() {
    OrphanPhotoFiles store = files.getIfAvailable();
    if (store == null) {
      if (!warnedNoStore) {
        warnedNoStore = true;
        log.warn("고아 사진 확인 작업자를 켰지만 사진 저장소 구현(OrphanPhotoFiles)이 없어 아무것도 지우지 않음: 사진 버킷 설정을 확인");
      }
      return new Result(0, 0, 0, 0);
    }
    return runOnce(store, clock::instant);
  }

  Result runOnce(OrphanPhotoFiles store, Supplier<Instant> now) {
    if (now.get().isBefore(skipUntil)) {
      return new Result(0, 0, 0, 0);
    }
    int deleted = 0;
    int kept = 0;
    int stopped = 0;
    int failed = 0;
    Instant budgetEnd = now.get().plus(runBudget);
    for (int i = 0; i < batchSize; i++) {
      Instant takenAt = now.get();
      if (!takenAt.isBefore(budgetEnd)) {
        break; // 꺼내지 않은 줄은 다음 판이 꺼낸다
      }
      Optional<DueCheck> next =
          transaction.execute(status ->
              checks.lockDue(takenAt, 1).stream()
                  .map(due -> checks.claim(due, takenAt))
                  .flatMap(Optional::stream)
                  .findFirst());
      if (next == null || next.isEmpty()) {
        break;
      }
      DueCheck claimed = next.get();
      OrphanPhotoFiles.Swept swept;
      try {
        swept = store.sweep(claimed);
      } catch (RuntimeException e) {
        failed++;
        count("failed");
        storeFailures++;
        skipUntil = now.get().plus(delay(storeFailures));
        log.warn(
            "고아 사진 파일 확인이 실패해 이 앱의 확인을 잠시 쉼(줄은 지우는 중으로 남음): outbox={}, error={}, 연속 실패={}",
            claimed.checkId(),
            e.getClass().getSimpleName(),
            storeFailures);
        break;
      }
      if (swept == OrphanPhotoFiles.Swept.STOPPED) {
        // 지우기 한 번이 stale-after의 절반을 넘겼다: 저장소가 느리다는 신호라 실패처럼 이번 판을 멈추고 쉰다(공용 스케줄러를 막지 않게)
        stopped++;
        count("stopped");
        storeFailures++;
        skipUntil = now.get().plus(delay(storeFailures));
        log.warn("고아 사진 파일 확인이 절반 확인에 걸려 멈춤(stale-after 뒤 다시): outbox={}", claimed.checkId());
        break;
      }
      storeFailures = 0;
      if (swept == OrphanPhotoFiles.Swept.DELETED) {
        deleted++;
        count("deleted");
      } else {
        kept++;
        count("kept");
      }
      try {
        Boolean done = transaction.execute(status -> checks.markDone(claimed));
        if (!Boolean.TRUE.equals(done)) {
          // 그 사이 같은 사진이 다시 등록됐거나 다른 작업자가 다시 가져갔다. 그쪽이 끝낸다
          log.warn("고아 사진 파일 확인 줄이 바뀌어 끝냄을 적지 않음: outbox={}", claimed.checkId());
        }
      } catch (RuntimeException e) {
        // 끝냄을 적지 못했다(DB). 줄은 지우는 중으로 남아 stale-after 뒤 다시 확인한다(다시 지워도 같음)
        log.error(
            "고아 사진 파일 확인 줄의 끝냄을 적지 못함: outbox={}, error={}",
            claimed.checkId(),
            e.getClass().getSimpleName());
      }
    }
    return new Result(deleted, kept, stopped, failed);
  }

  private void count(String result) {
    meters.counter(METRIC, "result", result).increment();
  }

  /** 시험에서 판 건너뛰기를 지운다(같은 작업자 빈을 여러 시험이 씀). */
  void clearStoreBackoff() {
    storeFailures = 0;
    skipUntil = Instant.MIN;
  }

  /** 이어진 실패 수로 정한 다음 간격: retry × 2^(실패−1), retry-max에서 멈춘다. */
  Duration delay(int failures) {
    Duration next = retry;
    for (int i = 1; i < failures && next.compareTo(retryMax) < 0; i++) {
      next = next.multipliedBy(2);
    }
    return next.compareTo(retryMax) > 0 ? retryMax : next;
  }
}
