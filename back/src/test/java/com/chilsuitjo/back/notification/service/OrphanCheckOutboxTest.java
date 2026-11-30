package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.DueCheck;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.PhotoFiles;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 고아 사진 확인 줄 잠가 꺼내기·끝냈다고 적기(#370 Q8, OPS-2, 04 5-1)를 실제 DB로 본다. 확인 시각은 먼 과거·미래로 잡아 다른 테스트의 줄과 섞이지
 * 않게 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class OrphanCheckOutboxTest {

  /** 다른 테스트의 줄(실제 시각 + 1시간)보다 앞서 꺼내지 않게, 이 테스트의 "지금"은 먼 과거다. */
  private static final Instant NOW = Instant.parse("2001-01-01T00:00:00Z");

  @Autowired private OrphanCheckOutbox checks;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;

  private final String prefix = "photos/test-" + UUID.randomUUID() + "/";

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND dedupe_key LIKE ?",
        "orphan-check:" + prefix + "%");
  }

  @Test
  void 시각이_지난_줄만_잠가_꺼내고_끝냈다고_적으면_다시_꺼내지_않는다() {
    PhotoFiles due = files("a");
    PhotoFiles notYet = files("b");
    checks.schedule(List.of(due), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    checks.schedule(List.of(notYet), NOW.minusSeconds(7200), NOW.plusSeconds(3600));

    List<DueCheck> first = due();

    assertThat(first).extracting(DueCheck::files).containsExactly(due);
    DueCheck check = first.getFirst();
    assertThat(done(check)).isTrue();
    assertThat(status(due)).isEqualTo("DONE");
    // 끝낸 줄은 다시 꺼내지 않고, 다시 끝냈다고 적어도 false다
    assertThat(due()).isEmpty();
    assertThat(done(check)).isFalse();

    // 같은 사진을 다시 등록하면 줄이 다시 대기가 된다(schedule)
    checks.schedule(List.of(due), NOW, NOW.minusSeconds(1));
    assertThat(status(due)).isEqualTo("PENDING");
  }

  @Test
  void 다른_확인_작업이_잡은_줄은_건너뛰고_재등록의_지우기는_끝날_때까지_기다린다() throws Exception {
    PhotoFiles file = files("c");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<List<DueCheck>> holder =
          pool.submit(() ->
              transaction.execute(status -> {
                List<DueCheck> got = mine(checks.lockDue(NOW, 100));
                locked.countDown();
                await(release);
                got.forEach(c -> checks.markDone(c));
                return got;
              }));
      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

      // 두 번째 확인 작업은 잡힌 줄을 건너뛴다(SKIP LOCKED)
      assertThat(due()).isEmpty();

      // 카드를 저장하는 트랜잭션의 지우기는 확인이 끝날 때까지 기다린다
      Future<?> clearing =
          pool.submit(() ->
              transaction.executeWithoutResult(
                  status -> checks.clear(List.of(file.originalKey()))));
      Thread.sleep(300);
      assertThat(clearing.isDone()).isFalse();

      release.countDown();
      assertThat(holder.get(10, TimeUnit.SECONDS)).hasSize(1);
      // 확인이 끝낸(DONE) 뒤라 카드 저장은 거절된다(지운 파일을 가리키는 카드를 남기지 않음)
      assertThatThrownBy(() -> clearing.get(10, TimeUnit.SECONDS))
          .hasCauseInstanceOf(BusinessException.class);
      assertThat(status(file)).isEqualTo("DONE");
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void 확인_중에_같은_사진을_다시_등록하면_확인이_끝난_뒤_줄이_다시_대기가_된다() throws Exception {
    PhotoFiles file = files("d");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> sweep =
          pool.submit(() ->
              transaction.executeWithoutResult(status -> {
                List<DueCheck> got = mine(checks.lockDue(NOW, 100));
                locked.countDown();
                await(release);
                got.forEach(c -> checks.markDone(c));
              }));
      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

      // 재등록은 복사 전에 확인 줄을 다시 잡는다. 확인 작업이 그 줄을 쥔 동안 기다린다(04 5-1)
      Future<?> reschedule =
          pool.submit(() -> checks.schedule(List.of(file), NOW, NOW.plusSeconds(3600)));
      Thread.sleep(300);
      assertThat(reschedule.isDone()).isFalse();

      release.countDown();
      sweep.get(10, TimeUnit.SECONDS);
      reschedule.get(10, TimeUnit.SECONDS);
      // 확인이 DONE으로 끝난 뒤 재등록이 다시 대기로 되돌리고 시각을 뒤로 민다
      assertThat(status(file)).isEqualTo("PENDING");
      assertThat(due()).isEmpty();
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void 확인_작업이_되돌아가면_줄은_대기로_남아_다음에_다시_꺼낸다() {
    PhotoFiles file = files("e");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));

    // 파일 지우기가 실패해 확인 트랜잭션이 되돌아간 경우
    assertThatThrownBy(() ->
            transaction.executeWithoutResult(status -> {
              mine(checks.lockDue(NOW, 100)).forEach(c -> checks.markDone(c));
              throw new IllegalStateException("파일 지우기 실패");
            }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(status(file)).isEqualTo("PENDING");
    assertThat(due()).extracting(DueCheck::files).containsExactly(file);
    assertThatThrownBy(() -> checks.markDone(new DueCheck(UUID.randomUUID(), file, NOW)))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void 확인이_파일을_지우고_끝낸_뒤_늦은_카드_저장의_지우기는_거절된다() {
    PhotoFiles late = files("f");
    PhotoFiles fresh = files("g");
    checks.schedule(List.of(fresh, late), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    // 확인 작업이 카드 저장보다 먼저 커밋한다: 카드가 없다고 보고 파일을 지운 뒤 끝냄(A 리뷰 6103942863 1번)
    transaction.executeWithoutResult(status ->
        mine(checks.lockDue(NOW, 100)).stream()
            .filter(c -> c.files().equals(late))
            .forEach(checks::markDone));
    assertThat(status(late)).isEqualTo("DONE");

    // 기다리던 카드 저장이 이어지면, 지운 파일을 가리키는 카드를 남기지 않게 거절한다. 거절한 사진의 순번(1)을 알린다
    assertThatThrownBy(() ->
            transaction.executeWithoutResult(
                status -> checks.clear(List.of(fresh.originalKey(), late.originalKey()))))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.errorCode()).isEqualTo(ErrorCode.PHOTO_CHECK_FAILED);
              assertThat(e.photoIndex()).contains(1);
            });
    // 되돌아가서 줄도 그대로다
    assertThat(status(fresh)).isEqualTo("PENDING");
    assertThat(status(late)).isEqualTo("DONE");

    // 줄이 아예 없는 키도 거절한다(복사 전에 늘 줄을 남기므로 정상 흐름에는 없다)
    assertThatThrownBy(() ->
            transaction.executeWithoutResult(
                status -> checks.clear(List.of(files("none").originalKey()))))
        .isInstanceOf(BusinessException.class);
    // 정상: 대기 줄만 있으면 지운다
    transaction.executeWithoutResult(status -> checks.clear(List.of(fresh.originalKey())));
    assertThat(status(fresh)).isNull();
  }

  @Test
  void 꺼낸_뒤_다시_등록된_줄은_다른_트랜잭션의_끝냄으로_바뀌지_않는다() {
    PhotoFiles file = files("h");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    DueCheck taken =
        transaction.execute(status ->
            mine(checks.lockDue(NOW, 100)).stream()
                .filter(c -> c.files().equals(file))
                .findFirst()
                .orElseThrow());
    // 그 트랜잭션이 끝난 뒤 같은 사진을 다시 등록해 시각이 바뀜
    checks.schedule(List.of(file), NOW, NOW.plusSeconds(3600));

    assertThat(done(taken)).isFalse();
    assertThat(status(file)).isEqualTo("PENDING");
  }

  @Test
  void 지우는_중인_줄은_같은_사진의_재등록과_카드_저장을_거절하고_지운_뒤_끝낸다() {
    PhotoFiles ok = files("i");
    PhotoFiles file = files("j");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    // 1) 카드가 없어 지우는 중을 커밋한다
    DueCheck claimed = transaction.execute(status -> checks.claim(one(file), NOW).orElseThrow());
    assertThat(status(file)).isEqualTo("SENDING");

    // 같은 표로 다시 시도: 같은 키로 복사하면 지우기가 새 파일을 지울 수 있어 거절한다(A 리뷰 1번). 순번은 그 파일의 자리(1)이고 앞 줄도 되돌아간다
    assertThatThrownBy(() -> checks.schedule(List.of(ok, file), NOW, NOW.plusSeconds(3600)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> {
              assertThat(e.errorCode()).isEqualTo(ErrorCode.PHOTO_CHECK_FAILED);
              assertThat(e.photoIndex()).contains(1);
            });
    assertThat(status(ok)).isNull();
    assertThat(status(file)).isEqualTo("SENDING");
    assertThatThrownBy(() ->
            transaction.executeWithoutResult(status -> checks.clear(List.of(file.originalKey()))))
        .isInstanceOf(BusinessException.class);

    // 2) 커밋 뒤 파일을 지우고 3) 새 트랜잭션에서 끝낸다. 끝난 뒤에는 재등록이 다시 대기로 되살린다
    assertThat(done(claimed)).isTrue();
    assertThat(status(file)).isEqualTo("DONE");
    checks.schedule(List.of(file), NOW, NOW.plusSeconds(3600));
    assertThat(status(file)).isEqualTo("PENDING");
  }

  @Test
  void 지우다_멈춘_줄은_정해진_시간이_지나면_다시_꺼내고_옛_가져감으로는_끝내지_않는다() {
    PhotoFiles file = files("k");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    DueCheck old =
        transaction.execute(status -> checks.claim(one(file), NOW.minusSeconds(60)).orElseThrow());

    // 방금 가져간 줄은 꺼내지 않고, 10분(app.outbox.recovery.stale-after 기본)이 지나면 다시 꺼낸다(A 리뷰 3번). 대기로 되돌리지
    // 않는다(2번)
    assertThat(due()).isEmpty();
    DueCheck again =
        transaction.execute(status -> {
          DueCheck stale =
              mine(checks.lockDue(NOW.plusSeconds(600), 100)).stream()
                  .filter(c -> c.files().equals(file))
                  .findFirst()
                  .orElseThrow();
          return checks.claim(stale, NOW.plusSeconds(600)).orElseThrow();
        });
    assertThat(status(file)).isEqualTo("SENDING");

    // 앞서 가져간 작업자가 늦게 끝내려 해도 바꾸지 않는다. 지금 가져간 값으로만 끝난다
    assertThat(done(old)).isFalse();
    assertThat(done(again)).isTrue();
    assertThat(status(file)).isEqualTo("DONE");
  }

  @Test
  void 가져간_시각에_나노초가_있어도_지운_뒤_끝낼_수_있고_그_사이_다시_등록되면_가져가지_않는다() {
    PhotoFiles file = files("l");
    checks.schedule(List.of(file), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    // 실제 서버 시계는 나노초를 줄 수 있다. DB는 마이크로초까지다
    DueCheck claimed =
        transaction.execute(
            status -> checks.claim(one(file), NOW.plusNanos(123_456_789)).orElseThrow());
    assertThat(done(claimed)).isTrue();

    PhotoFiles other = files("m");
    checks.schedule(List.of(other), NOW.minusSeconds(7200), NOW.minusSeconds(60));
    DueCheck taken = transaction.execute(status -> one(other));
    checks.schedule(List.of(other), NOW, NOW.plusSeconds(3600));
    java.util.Optional<DueCheck> late = transaction.execute(status -> checks.claim(taken, NOW));
    assertThat(late).isEmpty();
    assertThat(status(other)).isEqualTo("PENDING");
  }

  @Test
  void 키가_어긋나거나_망가진_줄은_꺼내지_않고_트랜잭션_밖이나_잘못된_수는_거절한다() {
    String key = "orphan-check:" + prefix + "broken/original.jpg";
    jdbc.update(
        "INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts,"
            + " next_attempt_at, created_at, version)"
            + " VALUES (?, 'ORPHAN_CHECK', ?, CAST(? AS jsonb), 'PENDING', 0, ?, ?, 0)",
        UUID.randomUUID(),
        key,
        "{\"originalKey\":\"photos/other/original.jpg\",\"thumbKey\":\"photos/other/thumb.jpg\"}",
        java.sql.Timestamp.from(NOW.minusSeconds(60)),
        java.sql.Timestamp.from(NOW.minusSeconds(7200)));

    assertThat(due()).isEmpty();
    // 다시 꺼내지 않게 실패로 둔다(LIMIT을 먹지 않게)
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.outbox WHERE dedupe_key = ?", String.class, key))
        .isEqualTo("FAILED");
    assertThatThrownBy(() -> checks.lockDue(NOW, 10))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> transaction.execute(status -> checks.lockDue(NOW, 0)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private List<DueCheck> due() {
    List<DueCheck> got = transaction.execute(status -> mine(checks.lockDue(NOW, 100)));
    return got == null ? List.of() : got;
  }

  /** 이 파일의 줄을 꺼낸 값. 같은 트랜잭션에서 부른다. */
  private DueCheck one(PhotoFiles file) {
    return mine(checks.lockDue(NOW, 100)).stream()
        .filter(c -> c.files().equals(file))
        .findFirst()
        .orElseThrow();
  }

  private boolean done(DueCheck check) {
    return Boolean.TRUE.equals(transaction.execute(status -> checks.markDone(check)));
  }

  private List<DueCheck> mine(List<DueCheck> due) {
    return due.stream().filter(c -> c.files().originalKey().startsWith(prefix)).toList();
  }

  private PhotoFiles files(String name) {
    return new PhotoFiles(prefix + name + "/original.jpg", prefix + name + "/thumb.jpg");
  }

  private String status(PhotoFiles file) {
    return jdbc
        .query(
            "SELECT status FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND dedupe_key = ?",
            (rs, i) -> rs.getString(1),
            "orphan-check:" + file.originalKey())
        .stream()
        .findFirst()
        .orElse(null);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
