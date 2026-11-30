package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.service.S3DeleteOutbox.DueDelete;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 사진 파일 삭제 작업자(06 PHO-5b, {@link S3DeleteOutbox}). 한 번 돌 때:
 *
 * <ol>
 *   <li>한 트랜잭션: 시각이 된 줄을 잠가 꺼내고({@code SKIP LOCKED}) 지우는 중으로 적어 커밋한다
 *   <li>트랜잭션 밖: 줄마다 원본·썸네일을 지운다({@link ErasedPhotoFiles})
 *   <li>줄마다 새 트랜잭션: 다 지웠으면 끝남, 실패했으면 대기로 되돌려 다음 시각을 정한다
 * </ol>
 *
 * <p>다시 시도 간격은 {@code app.photo-erase.worker.retry}에서 두 배씩 늘려 {@code retry-max}에서 멈춘다(제안값, #554).
 * 포기하지 않는다. 3단계 전에 앱이 멈추거나 DB가 실패하면 줄은 지우는 중으로 남고 {@code app.outbox.recovery.stale-after} 뒤 다시 꺼내
 * 다시 지운다. 로그에는 줄 ID와 오류 종류만 남긴다(키에는 호실 ID가 있다).
 *
 * <p>사진 저장소 구현이 없으면(사진 버킷이 없는 local·test) 아무것도 하지 않는다. 켜는 것은 {@link S3DeletePoller}의 설정이다.
 */
@Service
public class S3DeleteWorker {

  private static final Logger log = LoggerFactory.getLogger(S3DeleteWorker.class);

  private final S3DeleteOutbox deletes;
  private final ObjectProvider<ErasedPhotoFiles> files;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final int batchSize;
  private final Duration retry;
  private final Duration retryMax;

  S3DeleteWorker(
      S3DeleteOutbox deletes,
      ObjectProvider<ErasedPhotoFiles> files,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.photo-erase.worker.batch-size:50}") int batchSize,
      @Value("${app.photo-erase.worker.retry:1m}") Duration retry,
      @Value("${app.photo-erase.worker.retry-max:1h}") Duration retryMax) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("app.photo-erase.worker.batch-size는 1 이상이어야 해요");
    }
    if (retry == null || retry.compareTo(Duration.ofSeconds(1)) < 0) {
      throw new IllegalArgumentException("app.photo-erase.worker.retry는 1초 이상이어야 해요");
    }
    if (retryMax == null || retryMax.compareTo(retry) < 0) {
      throw new IllegalArgumentException("app.photo-erase.worker.retry-max는 retry 이상이어야 해요");
    }
    this.deletes = deletes;
    this.files = files;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.batchSize = batchSize;
    this.retry = retry;
    this.retryMax = retryMax;
  }

  /** 결과 수. */
  public record Result(int deleted, int retried) {}

  /** 한 번 돈다. 사진 저장소 구현이 없으면 아무것도 하지 않는다. */
  public Result runOnce() {
    ErasedPhotoFiles store = files.getIfAvailable();
    if (store == null) {
      return new Result(0, 0);
    }
    return runOnce(store, clock.instant());
  }

  Result runOnce(ErasedPhotoFiles store, Instant now) {
    List<DueDelete> claimed =
        transaction.execute(status ->
            deletes.lockDue(now, batchSize).stream()
                .map(due -> deletes.claim(due, now))
                .flatMap(Optional::stream)
                .toList());
    int deleted = 0;
    int retried = 0;
    for (DueDelete due : claimed) {
      try {
        store.delete(due.originalKey(), due.thumbKey());
      } catch (RuntimeException e) {
        Instant next = now.plus(delay(due.attempts()));
        Boolean kept = transaction.execute(status -> deletes.retryLater(due, next));
        log.warn(
            "사진 파일을 지우지 못해 다시 시도함: outbox={}, attempts={}, error={}, kept={}",
            due.deleteId(),
            due.attempts(),
            e.getClass().getSimpleName(),
            kept);
        retried++;
        continue;
      }
      Boolean done = transaction.execute(status -> deletes.markDone(due));
      if (Boolean.TRUE.equals(done)) {
        deleted++;
      } else {
        // 다른 작업자가 오래된 줄로 보고 다시 가져갔다. 그쪽이 다시 지우고 끝낸다
        log.warn("사진 파일은 지웠지만 줄이 바뀌어 끝냄을 적지 않음: outbox={}", due.deleteId());
      }
    }
    return new Result(deleted, retried);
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
