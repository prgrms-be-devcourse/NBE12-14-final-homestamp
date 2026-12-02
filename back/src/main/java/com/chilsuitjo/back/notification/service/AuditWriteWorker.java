package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.rule.DeletionAuditEntry;
import com.chilsuitjo.back.notification.service.AuditWriteOutbox.Claimed;
import com.chilsuitjo.back.notification.service.AuditWriteOutbox.DueWrite;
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
 * 삭제 기록 옮겨 쓰기 작업자(#775 8번, {@link AuditWriteOutbox}). 한 번 돌 때 줄마다:
 *
 * <ol>
 *   <li>한 트랜잭션: 시각이 된 줄 하나를 잠가 꺼내고({@code SKIP LOCKED}) 쓰는 중으로 적은 뒤 DB 함수로 그 줄의 기록을 읽고 커밋한다
 *   <li>트랜잭션 밖: 운영 버킷에 조건부로 파일을 만든다({@link DeletionAuditFiles}, {@code If-None-Match: *})
 *   <li>새 트랜잭션: 만들었으면 끝남, 같은 키가 있으면(412) 운영 확인 대기({@code FAILED}), 실패했으면 대기로 되돌려 다음 시각을 정한다
 * </ol>
 *
 * <p>S3가 만들었는데 3단계 전에 앱이 멈추거나 DB가 실패하면 줄은 쓰는 중으로 남고 {@code stale-after} 뒤 다시 꺼낸다. 그때는 412가 나서 운영 확인
 * 대기로 간다. 412는 내용이 같다는 증거가 아니므로 첫 시도든 다시 시도든 끝남으로 바꾸지 않는다.
 *
 * <p>줄과 기록이 맞지 않아 함수가 기록을 주지 않으면(만드는 쪽 결함) 쓰지 않고 {@code retry-max} 뒤로 미뤄 오래된 줄 지표에 남긴다. 로그에는 줄
 * ID·기록 ID·오류 종류만 남긴다(번호 HMAC·해시는 남기지 않음).
 *
 * <p>S3 호출 하나는 {@code stale-after}의 절반보다 짧다({@code S3Config}가 그렇지 않으면 앱을 시작하지 않음). 그래서 정상 쓰기 도중 다른
 * 작업자가 같은 줄을 다시 가져가 412로 바꾸지 않는다. 다만 쓰기는 성공했는데 결과 저장(DB)이 실패한 줄도 다시 꺼내면 412가 되고, 지표 {@code
 * homestamp.audit.write.exists}는 이것과 실제로 다른 파일이 있는 경우를 구분하지 못한다(운영 확인에서 체크섬으로 가림).
 *
 * <p>저장소 실패가 이어지면 공용 스케줄러를 붙잡지 않게 {@link S3DeleteWorker}처럼 판 전체를 잠시 건너뛴다. 운영 버킷 구현이 없으면(버킷 이름이 없는
 * local·test·지금의 prod) 아무것도 하지 않는다. 켜는 것은 {@link AuditWritePoller}의 설정이다.
 */
@Service
public class AuditWriteWorker {

  private static final Logger log = LoggerFactory.getLogger(AuditWriteWorker.class);

  private final AuditWriteOutbox writes;
  private final ObjectProvider<DeletionAuditFiles> files;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final int batchSize;
  private final Duration retry;
  private final Duration retryMax;
  private final Duration runBudget;

  /** 저장소 실패가 이어진 수와 그때까지 판을 건너뛸 시각(이 앱 메모리). 성공하면 지운다. */
  private int storeFailures;

  private Instant skipUntil = Instant.MIN;

  AuditWriteWorker(
      AuditWriteOutbox writes,
      ObjectProvider<DeletionAuditFiles> files,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.audit-write.worker.batch-size:50}") int batchSize,
      @Value("${app.audit-write.worker.retry:1m}") Duration retry,
      @Value("${app.audit-write.worker.retry-max:1h}") Duration retryMax,
      @Value("${app.audit-write.worker.run-budget:10s}") Duration runBudget) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("app.audit-write.worker.batch-size는 1 이상이어야 해요");
    }
    if (retry == null || retry.compareTo(Duration.ofSeconds(1)) < 0) {
      throw new IllegalArgumentException("app.audit-write.worker.retry는 1초 이상이어야 해요");
    }
    if (retryMax == null || retryMax.compareTo(retry) < 0) {
      throw new IllegalArgumentException("app.audit-write.worker.retry-max는 retry 이상이어야 해요");
    }
    if (runBudget == null || runBudget.isNegative() || runBudget.isZero()) {
      throw new IllegalArgumentException("app.audit-write.worker.run-budget은 0보다 커야 해요");
    }
    this.writes = writes;
    this.files = files;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.batchSize = batchSize;
    this.retry = retry;
    this.retryMax = retryMax;
    this.runBudget = runBudget;
  }

  /** 결과 수. {@code exists}는 같은 키의 파일이 있어 운영 확인 대기로 둔 줄이다. */
  public record Result(int written, int exists, int retried) {}

  /** 한 번 돈다. 운영 버킷 구현이 없으면 아무것도 하지 않는다. */
  public Result runOnce() {
    DeletionAuditFiles store = files.getIfAvailable();
    if (store == null) {
      return new Result(0, 0, 0);
    }
    return runOnce(store, clock::instant);
  }

  Result runOnce(DeletionAuditFiles store, Supplier<Instant> now) {
    if (now.get().isBefore(skipUntil)) {
      return new Result(0, 0, 0);
    }
    int written = 0;
    int exists = 0;
    int retried = 0;
    Instant budgetEnd = now.get().plus(runBudget);
    for (int i = 0; i < batchSize; i++) {
      Instant takenAt = now.get();
      if (!takenAt.isBefore(budgetEnd)) {
        break;
      }
      Optional<Claimed> next;
      try {
        next =
            transaction.execute(status ->
                writes.lockDue(takenAt, 1).stream()
                    .map(due -> writes.claim(due, takenAt))
                    .flatMap(Optional::stream)
                    .findFirst());
      } catch (RuntimeException e) {
        // 꺼내기·함수 읽기가 실패했다(DB, 함수 권한 등). 롤백이라 줄은 그대로이고 이번 판을 멈춘다
        log.error("삭제 기록 옮겨 쓰기 줄을 꺼내지 못함: error={}", e.getClass().getSimpleName());
        break;
      }
      if (next == null || next.isEmpty()) {
        break;
      }
      Claimed claimed = next.get();
      try {
        if (claimed.entry().isEmpty()) {
          unreadable(claimed.due(), now);
          retried++;
          continue;
        }
        Outcome outcome = write(store, claimed.due(), claimed.entry().get(), now);
        switch (outcome) {
          case WRITTEN -> {
            written++;
            storeFailures = 0;
          }
          case EXISTS -> {
            exists++;
            storeFailures = 0;
          }
          case SKIPPED -> retried++;
          case RETRY -> {
            retried++;
            storeFailures++;
            skipUntil = now.get().plus(delay(storeFailures));
            log.warn(
                "운영 버킷 쓰기가 실패해 이 앱의 삭제 기록 옮겨 쓰기를 잠시 쉼: 연속 실패={}, 다시 시작={}",
                storeFailures,
                skipUntil);
          }
        }
        if (outcome == Outcome.RETRY) {
          break;
        }
      } catch (RuntimeException e) {
        // 결과를 적지 못했다(DB). 줄은 쓰는 중으로 남아 stale-after 뒤 다시 꺼낸다
        log.error(
            "삭제 기록 옮겨 쓰기 줄의 결과를 적지 못함(쓰는 중으로 남음): outbox={}, error={}",
            claimed.due().writeId(),
            e.getClass().getSimpleName());
      }
    }
    return new Result(written, exists, retried);
  }

  private enum Outcome {
    WRITTEN,
    EXISTS,
    RETRY,
    SKIPPED
  }

  private Outcome write(
      DeletionAuditFiles store, DueWrite due, DeletionAuditEntry entry, Supplier<Instant> now) {
    DeletionAuditFiles.Result result;
    try {
      result = store.create(entry.objectKey(), entry.fileBody());
    } catch (IllegalArgumentException e) {
      // 이 줄만의 문제(키가 경로 밖 등)다. 저장소 장애가 아니라 판 전체를 쉬지 않고 이 줄만 미룬다
      unreadable(due, now);
      return Outcome.SKIPPED;
    } catch (RuntimeException e) {
      Instant nextAt = now.get().plus(delay(due.attempts()));
      Boolean kept = transaction.execute(status -> writes.retryLater(due, nextAt));
      log.warn(
          "삭제 기록 파일을 쓰지 못해 다시 시도함: outbox={}, attempts={}, error={}, kept={}",
          due.writeId(),
          due.attempts(),
          e.getClass().getSimpleName(),
          kept);
      return Outcome.RETRY;
    }
    if (result == DeletionAuditFiles.Result.CREATED) {
      Boolean done = transaction.execute(status -> writes.markDone(due));
      if (!Boolean.TRUE.equals(done)) {
        // 다른 작업자가 오래된 줄로 보고 다시 가져갔다. 그쪽은 412를 받아 운영 확인 대기로 둔다
        log.warn("삭제 기록 파일은 만들었지만 줄이 바뀌어 끝냄을 적지 않음: outbox={}", due.writeId());
      }
      return Outcome.WRITTEN;
    }
    Boolean failed = transaction.execute(status -> writes.markExists(due));
    log.error(
        "같은 키의 삭제 기록 파일이 이미 있어 운영 확인을 기다림(덮어쓰지 않음): outbox={}, deletionLog={}, attempts={}, kept={}",
        due.writeId(),
        entry.id(),
        due.attempts(),
        failed);
    return Outcome.EXISTS;
  }

  private void unreadable(DueWrite due, Supplier<Instant> now) {
    Instant nextAt = now.get().plus(retryMax);
    Boolean kept = transaction.execute(status -> writes.retryLater(due, nextAt));
    log.error("삭제 기록 옮겨 쓰기 줄이 기록과 맞지 않아 쓰지 않음(만드는 쪽 확인): outbox={}, kept={}", due.writeId(), kept);
  }

  /** 시험에서 판 건너뛰기를 지운다. */
  void clearStoreBackoff() {
    storeFailures = 0;
    skipUntil = Instant.MIN;
  }

  /** 이번까지 시도한 횟수로 정한 다음 간격: retry × 2^(시도−1), retry-max에서 멈춘다. */
  Duration delay(int attempts) {
    Duration next = retry;
    for (int i = 1; i < attempts && next.compareTo(retryMax) < 0; i++) {
      next = next.multipliedBy(2);
    }
    return next.compareTo(retryMax) > 0 ? retryMax : next;
  }
}
