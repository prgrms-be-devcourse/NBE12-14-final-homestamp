package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 사진 파일 삭제 작업자(06 PHO-5b). 실제 PostgreSQL에서 줄 상태가 실제 지우기 결과와 맞는지 본다. 시각을 2001년으로 두어 다른 테스트가 남긴 줄을
 * 꺼내지 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class S3DeleteWorkerTest {

  private static final Instant NOW = Instant.parse("2001-01-01T03:00:00.123456Z");

  @Autowired private S3DeleteOutbox deletes;
  @Autowired private S3DeleteWorker worker;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;
  @Autowired private MeterRegistry meters;

  private final String original = "photos/" + UUID.randomUUID() + "/a/original.jpg";
  private final String thumb = original.replace("original.jpg", "thumb.jpg");
  private final List<String> removed = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    worker.clearStoreBackoff();
    jdbc.update("DELETE FROM state.outbox WHERE dedupe_key LIKE ?", "s3-delete:photos/%/a/%");
  }

  @Test
  void 원본과_썸네일을_지운_뒤에만_끝남이_된다() {
    schedule(NOW);

    S3DeleteWorker.Result result = worker.runOnce(this::remove, () -> NOW);

    assertThat(result).isEqualTo(new S3DeleteWorker.Result(1, 0));
    assertThat(removed).containsExactly(original, thumb);
    assertThat(row()).containsEntry("status", "DONE").containsEntry("attempts", 1);
    assertThat(worker.runOnce(this::remove, () -> NOW.plusSeconds(3600)).deleted()).isZero();
    assertThat(removed).hasSize(2);
  }

  @Test
  void 썸네일에서_실패하면_끝남으로_적지_않고_다시_시도해_둘_다_지운다() {
    schedule(NOW);
    ErasedPhotoFiles thumbFails =
        (o, t) -> {
          removed.add(o);
          throw new IllegalStateException("S3 down");
        };

    assertThat(worker.runOnce(thumbFails, () -> NOW)).isEqualTo(new S3DeleteWorker.Result(0, 1));
    assertThat(row()).containsEntry("status", "PENDING").containsEntry("attempts", 1);
    assertThat(nextAttemptAt()).isEqualTo(NOW.plus(Duration.ofMinutes(1)));

    assertThat(worker.runOnce(this::remove, () -> NOW.plusSeconds(30)).deleted()).isZero();
    assertThat(worker.runOnce(this::remove, () -> NOW.plusSeconds(60)).deleted()).isEqualTo(1);
    assertThat(removed).containsExactly(original, original, thumb);
    assertThat(row()).containsEntry("status", "DONE").containsEntry("attempts", 2);
  }

  @Test
  void 실패가_이어져도_포기하지_않고_간격은_두_배씩_한_시간에서_멈춘다() {
    schedule(NOW);
    jdbc.update("UPDATE state.outbox SET attempts = 9 WHERE dedupe_key = ?", key());

    worker.runOnce(
        (o, t) -> {
          throw new IllegalStateException("S3 down");
        },
        () -> NOW);

    assertThat(row()).containsEntry("status", "PENDING").containsEntry("attempts", 10);
    assertThat(nextAttemptAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));
    assertThat(List.of(1, 2, 3, 6, 7, 30).stream().map(worker::delay))
        .containsExactly(
            Duration.ofMinutes(1),
            Duration.ofMinutes(2),
            Duration.ofMinutes(4),
            Duration.ofMinutes(32),
            Duration.ofHours(1),
            Duration.ofHours(1));
  }

  @Test
  void 지운_뒤_멈춘_줄은_오래되면_다시_지워_끝내고_막_가져간_줄은_건드리지_않는다() {
    schedule(NOW);
    jdbc.update(
        "UPDATE state.outbox SET status = 'SENDING', attempts = 1, next_attempt_at = ? WHERE dedupe_key = ?",
        Timestamp.from(NOW.minus(Duration.ofMinutes(5))),
        key());

    assertThat(worker.runOnce(this::remove, () -> NOW).deleted()).isZero();
    assertThat(removed).isEmpty();

    assertThat(worker.runOnce(this::remove, () -> NOW.plus(Duration.ofMinutes(6))).deleted())
        .isEqualTo(1);
    assertThat(removed).containsExactly(original, thumb);
    assertThat(row()).containsEntry("status", "DONE").containsEntry("attempts", 2);
  }

  @Test
  void 다른_작업자가_다시_가져간_뒤에는_이전_작업자의_끝냄과_다시_시도가_적히지_않는다() {
    schedule(NOW);
    S3DeleteOutbox.DueDelete old =
        transaction.execute(
            s -> deletes.claim(deletes.lockDue(NOW, 1).getFirst(), NOW).orElseThrow());
    // 이전 작업자가 멈춘 사이 오래된 줄로 보고 새 작업자가 다시 가져가 지우는 중이다
    Instant later = NOW.plus(Duration.ofMinutes(11));
    S3DeleteOutbox.DueDelete current =
        transaction.execute(
            s -> deletes.claim(deletes.lockDue(later, 1).getFirst(), later).orElseThrow());

    Boolean oldDone = transaction.execute(s -> deletes.markDone(old));
    Boolean oldRetry = transaction.execute(s -> deletes.retryLater(old, NOW.plusSeconds(60)));
    assertThat(oldDone).isFalse();
    assertThat(oldRetry).isFalse();
    assertThat(row()).containsEntry("status", "SENDING").containsEntry("attempts", 2);
    Boolean currentDone = transaction.execute(s -> deletes.markDone(current));
    assertThat(currentDone).isTrue();
    assertThat(row()).containsEntry("status", "DONE");
  }

  @Test
  void 지울_키를_알_수_없으면_지우지_않고_실패로_남겨_센다() {
    schedule(NOW);
    jdbc.update(
        "UPDATE state.outbox SET payload = jsonb_build_object('originalKey', 'pending/x', 'thumbKey', ?)"
            + " WHERE dedupe_key = ?",
        thumb,
        key());
    long before = deletes.countFailed();

    assertThat(worker.runOnce(this::remove, () -> NOW)).isEqualTo(new S3DeleteWorker.Result(0, 0));

    assertThat(removed).isEmpty();
    assertThat(row()).containsEntry("status", "FAILED");
    assertThat(deletes.countFailed()).isEqualTo(before + 1);
    assertThat(meters.get("homestamp.photo.erase.failed").gauge().value())
        .isGreaterThanOrEqualTo(1);
  }

  @Test
  void 중복_방지_키가_비어도_작업자를_멈추지_않고_그_줄만_실패로_둔다() {
    schedule(NOW);
    UUID id =
        jdbc.queryForObject("SELECT id FROM state.outbox WHERE dedupe_key = ?", UUID.class, key());
    jdbc.update("UPDATE state.outbox SET dedupe_key = NULL WHERE id = ?", id);
    try {
      assertThat(worker.runOnce(this::remove, () -> NOW))
          .isEqualTo(new S3DeleteWorker.Result(0, 0));
      assertThat(removed).isEmpty();
      assertThat(
              jdbc.queryForObject("SELECT status FROM state.outbox WHERE id = ?", String.class, id))
          .isEqualTo("FAILED");
    } finally {
      jdbc.update("DELETE FROM state.outbox WHERE id = ?", id);
    }
  }

  @Test
  void 키를_몰라_실패로_둔_줄_뒤에도_이번_판에서_다음_줄을_지운다() {
    String otherOriginal = "photos/" + UUID.randomUUID() + "/a/original.jpg";
    String otherThumb = otherOriginal.replace("original.jpg", "thumb.jpg");
    schedule(NOW.minusSeconds(1));
    jdbc.update(
        "UPDATE state.outbox SET payload = jsonb_build_object('originalKey', 'pending/x', 'thumbKey', ?)"
            + " WHERE dedupe_key = ?",
        thumb,
        key());
    transaction.executeWithoutResult(s -> deletes.schedule(otherOriginal, otherThumb, NOW));

    assertThat(worker.runOnce(this::remove, () -> NOW)).isEqualTo(new S3DeleteWorker.Result(1, 0));

    assertThat(row()).containsEntry("status", "FAILED");
    assertThat(removed).containsExactly(otherOriginal, otherThumb);
  }

  @Test
  void 여러_줄을_꺼낼_때_실패로_둔_줄을_채우며_이미_담은_줄을_다시_담지_않는다() {
    List<String> originals = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      String o = "photos/" + UUID.randomUUID() + "/a/original.jpg";
      originals.add(o);
      Instant at = NOW.minusSeconds(2 - i);
      transaction.executeWithoutResult(
          s -> deletes.schedule(o, o.replace("original.jpg", "thumb.jpg"), at));
    }
    // 두 번째로 나올 줄(가장 이른 줄 다음)을 키를 모르는 줄로 둔다
    schedule(NOW.minusSeconds(3));
    jdbc.update(
        "UPDATE state.outbox SET next_attempt_at = ? WHERE dedupe_key = ?",
        Timestamp.from(NOW.minusMillis(2500)),
        key());
    jdbc.update(
        "UPDATE state.outbox SET payload = jsonb_build_object('originalKey', 'pending/x', 'thumbKey', ?)"
            + " WHERE dedupe_key = ?",
        thumb,
        key());

    List<String> got =
        transaction.execute(s ->
            deletes.lockDue(NOW, 3).stream().map(S3DeleteOutbox.DueDelete::originalKey).toList());

    assertThat(got).containsExactlyElementsOf(originals);
    assertThat(row()).containsEntry("status", "FAILED");
  }

  @Test
  void S3_삭제가_실패하면_이번_판을_멈추고_남은_줄은_꺼내지_않는다() {
    String otherOriginal = "photos/" + UUID.randomUUID() + "/a/original.jpg";
    schedule(NOW.minusSeconds(1));
    transaction.executeWithoutResult(s ->
        deletes.schedule(otherOriginal, otherOriginal.replace("original.jpg", "thumb.jpg"), NOW));
    List<String> tried = new ArrayList<>();

    S3DeleteWorker.Result result =
        worker.runOnce(
            (o, t) -> {
              tried.add(o);
              throw new IllegalStateException("S3 down");
            },
            () -> NOW);

    // 저장소 장애면 줄마다 제한 시간을 기다려 같은 스케줄러의 문자 작업을 막으므로 한 줄에서 멈춘다
    assertThat(result).isEqualTo(new S3DeleteWorker.Result(0, 1));
    assertThat(tried).containsExactly(original);
    assertThat(
            jdbc.queryForMap(
                "SELECT status, attempts FROM state.outbox WHERE dedupe_key = ?",
                "s3-delete:" + otherOriginal))
        .containsEntry("status", "PENDING")
        .containsEntry("attempts", 0);
  }

  @Test
  void 저장소가_실패하면_다음_판들은_다시_시도_간격만큼_저장소를_부르지_않고_성공하면_원래대로_돈다() {
    String otherOriginal = "photos/" + UUID.randomUUID() + "/a/original.jpg";
    schedule(NOW.minusSeconds(1));
    transaction.executeWithoutResult(s ->
        deletes.schedule(otherOriginal, otherOriginal.replace("original.jpg", "thumb.jpg"), NOW));
    List<String> tried = new ArrayList<>();
    ErasedPhotoFiles down =
        (o, t) -> {
          tried.add(o);
          throw new IllegalStateException("S3 down");
        };

    worker.runOnce(down, () -> NOW);
    // 판을 멈춘 뒤에도 다음 판(60초 뒤)이 다른 줄로 같은 제한 시간을 또 기다리지 않게 1분 동안 판 전체를 건너뛴다
    assertThat(worker.runOnce(down, () -> NOW.plusSeconds(30)))
        .isEqualTo(new S3DeleteWorker.Result(0, 0));
    assertThat(tried).containsExactly(original);

    // 1분 뒤 다시 실패하면 두 배(2분) 쉰다
    worker.runOnce(down, () -> NOW.plusSeconds(60));
    assertThat(tried).hasSize(2);
    assertThat(worker.runOnce(down, () -> NOW.plusSeconds(170)).deleted()).isZero();
    assertThat(tried).hasSize(2);

    // 저장소가 살아나면 지우고 간격을 처음으로 되돌린다
    assertThat(worker.runOnce(this::remove, () -> NOW.plus(Duration.ofHours(2))).deleted())
        .isEqualTo(2);
    // 한 번 더 실패해도 쉬는 간격은 처음(1분)부터 다시 센다
    String third = "photos/" + UUID.randomUUID() + "/a/original.jpg";
    transaction.executeWithoutResult(s ->
        deletes.schedule(
            third, third.replace("original.jpg", "thumb.jpg"), NOW.plus(Duration.ofHours(3))));
    worker.runOnce(down, () -> NOW.plus(Duration.ofHours(3)));
    assertThat(
            worker
                .runOnce(this::remove, () -> NOW.plus(Duration.ofHours(3)).plusSeconds(61))
                .deleted())
        .isEqualTo(1);
  }

  @Test
  void 시간_예산이_지나면_새_줄을_꺼내지_않고_이미_꺼낸_줄은_결과까지_적는다() {
    // S3가 느리지만 성공한다: 지울 때마다 6초가 흐른다(예산 10초)
    List<String> originals = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      String o = "photos/" + UUID.randomUUID() + "/a/original.jpg";
      originals.add(o);
      Instant at = NOW.minusSeconds(3 - i);
      transaction.executeWithoutResult(
          s -> deletes.schedule(o, o.replace("original.jpg", "thumb.jpg"), at));
    }
    Instant[] clock = {NOW};

    S3DeleteWorker.Result result =
        worker.runOnce(
            (o, t) -> {
              remove(o, t);
              clock[0] = clock[0].plusSeconds(6);
            },
            () -> clock[0]);

    // 두 번째 줄은 6초에 꺼내 12초(예산 뒤)에 끝났지만 끝남까지 적었다. 세 번째 줄은 꺼내지 않았다
    assertThat(result).isEqualTo(new S3DeleteWorker.Result(2, 0));
    assertThat(statusOf(originals.get(1))).isEqualTo("DONE");
    assertThat(statusOf(originals.get(2))).isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT attempts FROM state.outbox WHERE dedupe_key = ?",
                Integer.class,
                "s3-delete:" + originals.get(2)))
        .isZero();

    // 다음 판이 남은 줄을 꺼낸다
    assertThat(worker.runOnce(this::remove, () -> NOW.plusSeconds(60)).deleted()).isEqualTo(1);
    assertThat(statusOf(originals.get(2))).isEqualTo("DONE");
  }

  @Test
  void 끝나지_않은_줄을_생긴_시각으로_세고_끝난_줄은_세지_않는다() {
    schedule(NOW);
    Instant dayLater = NOW.plus(Duration.ofHours(24)).plusSeconds(1);
    assertThat(deletes.countOverdue(dayLater)).isEqualTo(1);
    assertThat(deletes.countOverdue(NOW)).isZero();

    worker.runOnce(this::remove, () -> NOW);
    assertThat(deletes.countOverdue(dayLater)).isZero();
    assertThat(meters.find("homestamp.photo.erase.overdue").gauge()).isNotNull();
  }

  @Test
  void 사진_저장소가_없으면_줄을_건드리지_않는다() {
    schedule(NOW);

    assertThat(worker.runOnce()).isEqualTo(new S3DeleteWorker.Result(0, 0));
    assertThat(row()).containsEntry("status", "PENDING").containsEntry("attempts", 0);
  }

  private void remove(String originalKey, String thumbKey) {
    removed.add(originalKey);
    removed.add(thumbKey);
  }

  private void schedule(Instant at) {
    transaction.executeWithoutResult(status -> deletes.schedule(original, thumb, at));
  }

  private String statusOf(String originalKey) {
    return jdbc.queryForObject(
        "SELECT status FROM state.outbox WHERE dedupe_key = ?",
        String.class,
        "s3-delete:" + originalKey);
  }

  private String key() {
    return "s3-delete:" + original;
  }

  private Map<String, Object> row() {
    return jdbc.queryForMap(
        "SELECT status, attempts FROM state.outbox WHERE dedupe_key = ?", key());
  }

  private Instant nextAttemptAt() {
    return jdbc.queryForObject(
            "SELECT next_attempt_at FROM state.outbox WHERE dedupe_key = ?", Timestamp.class, key())
        .toInstant();
  }
}
