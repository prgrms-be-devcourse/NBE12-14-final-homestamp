package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.service.S3DeleteOutbox.DueDelete;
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
 * 사진 파일 삭제 작업자(06 PHO-5b, {@link S3DeleteOutbox}). 한 번 돌 때:
 *
 * <ol>
 *   <li>한 트랜잭션: 시각이 된 줄 하나를 잠가 꺼내고({@code SKIP LOCKED}) 지우는 중으로 적어 커밋한다
 *   <li>트랜잭션 밖: 줄마다 원본·썸네일을 지운다({@link ErasedPhotoFiles})
 *   <li>새 트랜잭션: 다 지웠으면 끝남, 실패했으면 대기로 되돌려 다음 시각을 정한다. {@code batch-size}만큼 되풀이한다
 * </ol>
 *
 * <p>한 판은 {@code batch-size} 줄과 {@code run-budget} 중 먼저 닿는 쪽에서 새 줄을 꺼내지 않는다. 예산은 <b>새 줄을 꺼낼지</b>만
 * 가르는 값이라 판의 최대 실행 시간이 아니다: 이미 꺼낸 줄은 S3 호출(호출당 제한 시간 {@code app.storage.s3.api-call-timeout})과 결과
 * 저장까지 마치므로, 한 판은 예산 + 줄 하나의 시간(원본·썸네일 호출 두 번 + DB)까지 걸릴 수 있다. S3가 느리지만 계속 성공할 때 공용 스케줄러를 {@code
 * batch-size} 줄 내내 붙잡지 않게 하려는 것이다(#622 뒤 인프라 지적). 예산은 0보다 커서 판마다 첫 줄은 꺼낸다.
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
  private final Duration runBudget;

  /**
   * 저장소 실패가 이어진 수와 그때까지 판을 건너뛸 시각(이 앱 메모리, 스케줄러 스레드 하나만 씀). 판을 멈춰도 다음 판은 다른 줄을 꺼내 같은 제한 시간을 또
   * 기다리므로, 저장소가 죽어 있는 동안 공용 스케줄러(문자·재통지·미확인 타이머)가 판마다 막힌다. 그래서 실패하면 줄의 다시 시도와 같은 간격(1분부터 두 배, 1시간
   * 상한)만큼 판 전체를 건너뛴다. 성공하면 지운다. 앱을 다시 띄우면 처음부터 센다.
   */
  private int storeFailures;

  private Instant skipUntil = Instant.MIN;

  S3DeleteWorker(
      S3DeleteOutbox deletes,
      ObjectProvider<ErasedPhotoFiles> files,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.photo-erase.worker.batch-size:50}") int batchSize,
      @Value("${app.photo-erase.worker.retry:1m}") Duration retry,
      @Value("${app.photo-erase.worker.retry-max:1h}") Duration retryMax,
      @Value("${app.photo-erase.worker.run-budget:10s}") Duration runBudget) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("app.photo-erase.worker.batch-size는 1 이상이어야 해요");
    }
    if (retry == null || retry.compareTo(Duration.ofSeconds(1)) < 0) {
      throw new IllegalArgumentException("app.photo-erase.worker.retry는 1초 이상이어야 해요");
    }
    if (retryMax == null || retryMax.compareTo(retry) < 0) {
      throw new IllegalArgumentException("app.photo-erase.worker.retry-max는 retry 이상이어야 해요");
    }
    if (runBudget == null || runBudget.isNegative() || runBudget.isZero()) {
      throw new IllegalArgumentException("app.photo-erase.worker.run-budget은 0보다 커야 해요");
    }
    this.deletes = deletes;
    this.files = files;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.batchSize = batchSize;
    this.retry = retry;
    this.retryMax = retryMax;
    this.runBudget = runBudget;
  }

  /** 결과 수. */
  public record Result(int deleted, int retried) {}

  /** 한 번 돈다. 사진 저장소 구현이 없으면 아무것도 하지 않는다. */
  public Result runOnce() {
    ErasedPhotoFiles store = files.getIfAvailable();
    if (store == null) {
      return new Result(0, 0);
    }
    return runOnce(store, clock::instant);
  }

  /**
   * 한 줄씩 꺼내 지운다. 줄마다 시각을 새로 읽고 꺼냄·끝냄을 따로 커밋해서, 한 줄이 지우는 중으로 머무는 시간은 그 줄의 S3 호출 두 번뿐이다(배치 전체가 {@code
   * stale-after}를 넘겨 다른 작업자가 같은 줄을 다시 가져가지 않게).
   *
   * <p>S3 삭제가 실패하면 그 줄을 다시 시도로 돌리고 이번 판을 멈춘다. 저장소 장애(응답 없음·권한 회수)면 줄마다 제한 시간을 기다려 같은 스케줄러를 쓰는
   * 문자·재통지·미확인 타이머를 오래 막기 때문이다(#622 C·B 리뷰). 한 사진만의 오류였다면 남은 줄은 다음 판에 이어 간다. 지울 키를 몰라 {@code
   * FAILED}로 둔 줄은 그 줄만의 일이라 이어 간다({@link S3DeleteOutbox#lockDue}).
   */
  Result runOnce(ErasedPhotoFiles store, Supplier<Instant> now) {
    if (now.get().isBefore(skipUntil)) {
      return new Result(0, 0);
    }
    int deleted = 0;
    int retried = 0;
    Instant budgetEnd = now.get().plus(runBudget);
    for (int i = 0; i < batchSize; i++) {
      Instant takenAt = now.get();
      if (!takenAt.isBefore(budgetEnd)) {
        // 예산이 지났다. 꺼내지 않은 줄은 대기 그대로 다음 판이 꺼낸다
        break;
      }
      Optional<DueDelete> next =
          transaction.execute(status ->
              deletes.lockDue(takenAt, 1).stream()
                  .map(due -> deletes.claim(due, takenAt))
                  .flatMap(Optional::stream)
                  .findFirst());
      if (next == null || next.isEmpty()) {
        break;
      }
      DueDelete due = next.get();
      try {
        if (erase(store, due, now)) {
          deleted++;
          storeFailures = 0;
        } else {
          retried++;
          storeFailures++;
          skipUntil = now.get().plus(delay(storeFailures));
          log.warn(
              "사진 저장소 삭제가 실패해 이 앱의 사진 파일 삭제를 잠시 쉼: 연속 실패={}, 다시 시작={}", storeFailures, skipUntil);
          break;
        }
      } catch (RuntimeException e) {
        // 끝냄·다시 시도를 적지 못했다(DB). 줄은 지우는 중으로 남아 stale-after 뒤 다시 지운다. 다음 줄은 이어 간다
        log.error(
            "사진 파일 삭제 줄의 결과를 적지 못함(지우는 중으로 남음): outbox={}, error={}",
            due.deleteId(),
            e.getClass().getSimpleName());
      }
    }
    return new Result(deleted, retried);
  }

  /** 두 키를 지우고 결과를 적는다. 다 지웠으면 참, 다시 시도로 돌렸으면 거짓. */
  private boolean erase(ErasedPhotoFiles store, DueDelete due, Supplier<Instant> now) {
    try {
      store.delete(due.originalKey(), due.thumbKey());
    } catch (RuntimeException e) {
      Instant nextAt = now.get().plus(delay(due.attempts()));
      Boolean kept = transaction.execute(status -> deletes.retryLater(due, nextAt));
      log.warn(
          "사진 파일을 지우지 못해 다시 시도함: outbox={}, attempts={}, error={}, kept={}",
          due.deleteId(),
          due.attempts(),
          e.getClass().getSimpleName(),
          kept);
      return false;
    }
    Boolean done = transaction.execute(status -> deletes.markDone(due));
    if (!Boolean.TRUE.equals(done)) {
      // 다른 작업자가 오래된 줄로 보고 다시 가져갔다. 그쪽이 다시 지우고 끝낸다
      log.warn("사진 파일은 지웠지만 줄이 바뀌어 끝냄을 적지 않음: outbox={}", due.deleteId());
    }
    return true;
  }

  /** 시험에서 판 건너뛰기를 지운다(같은 작업자 빈을 여러 시험이 씀). */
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
