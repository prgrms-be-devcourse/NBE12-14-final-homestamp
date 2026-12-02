package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.DueCheck;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.PhotoFiles;
import com.chilsuitjo.back.notification.service.OrphanPhotoFiles.Swept;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
 * 고아 사진 파일 확인 작업자(OPS-2, #554). 실제 PostgreSQL의 확인 줄과 가짜 {@link OrphanPhotoFiles}로 줄 상태가 sweep 결과와
 * 맞는지 본다. 실제 photo 구현과 #687 경로(겹친 제출·거절된 시도·원본만 복사)는 C 시험이 맡는다(C #554 7298590886). 시각을 1990년으로 두어
 * 다른 테스트가 남긴 줄을 꺼내지 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class OrphanCheckWorkerTest {

  private static final Instant NOW = Instant.parse("1990-01-01T03:00:00.123456Z");

  @Autowired private OrphanCheckOutbox checks;
  @Autowired private OrphanCheckWorker worker;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;
  @Autowired private MeterRegistry meters;

  private final String prefix = "photos/worker-" + UUID.randomUUID() + "/";
  private final List<DueCheck> swept = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    worker.clearStoreBackoff();
    jdbc.update(
        "DELETE FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND dedupe_key LIKE ?",
        "orphan-check:" + prefix + "%");
  }

  @Test
  void 지웠거나_카드가_있으면_끝내고_줄마다_그_줄을_가져간_시각을_넘긴다() {
    PhotoFiles a = files("a");
    PhotoFiles b = files("b");
    schedule(NOW, a, b);
    double before = counted("deleted");
    List<Instant> clock =
        new ArrayList<>(List.of(NOW, NOW, NOW.plusSeconds(1), NOW.plusSeconds(2)));

    OrphanCheckWorker.Result result =
        worker.runOnce(
            claimed -> {
              swept.add(claimed);
              return claimed.files().equals(a) ? Swept.DELETED : Swept.KEPT;
            },
            () -> clock.size() > 1 ? clock.removeFirst() : clock.getFirst());

    assertThat(result).isEqualTo(new OrphanCheckWorker.Result(1, 1, 0, 0));
    assertThat(status(a)).isEqualTo("DONE");
    assertThat(status(b)).isEqualTo("DONE");
    // 한 줄씩 꺼내 줄마다 시각을 새로 읽는다(뒤쪽 줄이 앞 줄의 시각으로 절반 확인에 걸리지 않게)
    assertThat(swept).extracting(DueCheck::checkAt).doesNotHaveDuplicates();
    assertThat(counted("deleted")).isEqualTo(before + 1);
  }

  @Test
  void 확인_시각이_안_된_줄은_꺼내지_않는다() {
    PhotoFiles a = files("a");
    schedule(NOW.plus(Duration.ofHours(1)), a);

    assertThat(worker.runOnce(this::delete, () -> NOW).deleted()).isZero();
    assertThat(swept).isEmpty();
    assertThat(status(a)).isEqualTo("PENDING");
  }

  @Test
  void 절반_확인에_걸려_멈추면_지우는_중으로_남고_이번_판을_멈추며_오래되면_다시_꺼내_끝낸다() {
    PhotoFiles a = files("a");
    schedule(NOW, a);
    double before = counted("stopped");

    assertThat(worker.runOnce(c -> Swept.STOPPED, () -> NOW).stopped()).isEqualTo(1);
    assertThat(status(a)).isEqualTo("SENDING");
    assertThat(counted("stopped")).isEqualTo(before + 1);
    worker.clearStoreBackoff();
    // 막 가져간 줄은 건드리지 않는다
    assertThat(worker.runOnce(this::delete, () -> NOW.plus(Duration.ofMinutes(5))).deleted())
        .isZero();
    // stale-after(10분)가 지나면 다시 꺼내 지운다
    assertThat(worker.runOnce(this::delete, () -> NOW.plus(Duration.ofMinutes(11))).deleted())
        .isEqualTo(1);
    assertThat(status(a)).isEqualTo("DONE");
  }

  @Test
  void 저장소가_실패하면_줄을_지우는_중으로_두고_이번_판과_다음_판을_쉰다() {
    PhotoFiles a = files("a");
    PhotoFiles b = files("b");
    schedule(NOW, a, b);

    OrphanCheckWorker.Result result =
        worker.runOnce(
            c -> {
              throw new IllegalStateException("S3 down");
            },
            () -> NOW);

    assertThat(result).isEqualTo(new OrphanCheckWorker.Result(0, 0, 0, 1));
    assertThat(counted("failed")).isPositive();
    // 실패한 줄은 대기로 되돌리지 않고(반쯤 지운 파일에 카드가 붙지 않게) 다른 줄은 꺼내지 않는다
    assertThat(List.of(status(a), status(b))).containsExactlyInAnyOrder("SENDING", "PENDING");
    // 1분 동안 이 앱의 판을 건너뛴다
    assertThat(worker.runOnce(this::delete, () -> NOW.plusSeconds(30)).deleted()).isZero();
    assertThat(worker.runOnce(this::delete, () -> NOW.plusSeconds(61)).deleted()).isEqualTo(1);
  }

  @Test
  void 지우는_사이_같은_사진이_다시_등록되면_끝냄을_적지_않는다() {
    PhotoFiles a = files("a");
    schedule(NOW, a);

    worker.runOnce(
        claimed -> {
          // 지우는 중인 줄은 재등록을 거절하므로, 다른 작업자가 오래된 줄로 다시 가져간 경우를 흉내 낸다
          jdbc.update(
              "UPDATE state.outbox SET next_attempt_at = ? WHERE dedupe_key = ?",
              Timestamp.from(NOW.plusSeconds(1)),
              "orphan-check:" + a.originalKey());
          return Swept.DELETED;
        },
        () -> NOW);

    assertThat(status(a)).isEqualTo("SENDING");
  }

  @Test
  void 구현이_없으면_아무것도_하지_않는다() {
    PhotoFiles a = files("a");
    schedule(NOW, a);

    // test 프로필에는 사진 저장소 구현이 없다
    assertThat(worker.runOnce()).isEqualTo(new OrphanCheckWorker.Result(0, 0, 0, 0));
    assertThat(status(a)).isEqualTo("PENDING");
  }

  @Test
  void 계속_실패해_오래_남은_줄과_키를_몰라_실패한_줄을_지표로_세고_줄은_끝내지_않는다() {
    PhotoFiles stuck = files("stuck");
    PhotoFiles fresh = files("fresh");
    PhotoFiles broken = files("broken");
    // 저장소가 실패하는 판은 한 줄만 잡는다. 꺼내는 순서(next_attempt_at, id)에서 ID는 같은 밀리초 안에서 무작위라, 잡힐 줄을 확인 시각으로
    // 정해 둔다(같은 시각이면 broken이 잡혀 아래에서 FAILED로 바뀌고 오래 남은 줄이 0이 됨, #792)
    schedule(NOW.minusSeconds(1), stuck);
    schedule(NOW, fresh, broken);
    // 지표는 실제 시계로 센다. 만든 시각을 지금 기준으로 둔다(시험 시각 1990년이면 모두 밀린 것으로 셈)
    jdbc.update(
        "UPDATE state.outbox SET created_at = now() WHERE kind = 'ORPHAN_CHECK' AND dedupe_key LIKE ?",
        "orphan-check:" + prefix + "%");
    // 지우기가 계속 실패한 줄(지우는 중)이 하루 넘게 남음
    worker.runOnce(
        c -> {
          throw new IllegalStateException("S3 down");
        },
        () -> NOW);
    String stuckKey = "orphan-check:" + stuck.originalKey();
    assertThat(own("status = 'SENDING'")).isEqualTo(1);
    assertThat(status(stuck)).isEqualTo("SENDING");
    jdbc.update(
        "UPDATE state.outbox SET created_at = now() - interval '25 hours' WHERE dedupe_key = ?",
        stuckKey);
    jdbc.update(
        "UPDATE state.outbox SET status = 'FAILED' WHERE dedupe_key = ?",
        "orphan-check:" + broken.originalKey());

    // 지표는 DB 전체를 센다. 캐시된 다른 시험 맥락의 예약 작업도 같은 DB 줄을 언제든 바꿀 수 있어 앞뒤 차이로 보지 않는다(#771·#777 CI에서
    // 흔들림). 이 시험 줄이 지표 조건에 드는지(접두어로 셈)와, 지표 값이 같은 순간 DB 전체를 같은 조건으로 센 값과 같은지를 본다
    assertThat(own("status IN ('PENDING', 'SENDING') AND created_at < now() - interval '24 hours'"))
        .isEqualTo(1);
    assertThat(own("status = 'FAILED'")).isEqualTo(1);
    assertGaugeMatchesDb(
        "overdue", "status IN ('PENDING', 'SENDING') AND created_at < now() - interval '24 hours'");
    assertGaugeMatchesDb("failed", "status = 'FAILED'");
    // 상한은 경고로만 쓴다: 오래 남은 줄도 지우는 중 그대로다
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.outbox WHERE dedupe_key = ?", String.class, stuckKey))
        .isEqualTo("SENDING");
  }

  /** 이 시험이 만든 고아 확인 줄 가운데 조건에 드는 수. */
  private long own(String condition) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND dedupe_key LIKE ? AND "
            + condition,
        Long.class,
        "orphan-check:" + prefix + "%");
  }

  /**
   * 지표 값이 DB 전체를 같은 조건으로 센 값과 같은지. 두 읽기 사이에 다른 맥락의 작업이 줄을 바꿀 수 있어, 앞뒤 DB 값이 같은 한 번을 찾을 때까지 몇 번 다시
   * 읽는다.
   */
  private void assertGaugeMatchesDb(String name, String condition) {
    String sql = "SELECT count(*) FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND " + condition;
    long before = 0;
    double value = 0;
    long after = -1;
    for (int i = 0; i < 20 && before != after; i++) {
      before = jdbc.queryForObject(sql, Long.class);
      value = gauge(name);
      after = jdbc.queryForObject(sql, Long.class);
    }
    assertThat(before).as("DB 값이 계속 바뀌어 비교하지 못함").isEqualTo(after);
    assertThat(value).isEqualTo((double) after);
  }

  private double gauge(String name) {
    return meters.get(OrphanCheckWorker.METRIC + "." + name).gauge().value();
  }

  private Swept delete(DueCheck claimed) {
    swept.add(claimed);
    return Swept.DELETED;
  }

  private void schedule(Instant checkAt, PhotoFiles... files) {
    checks.schedule(List.of(files), checkAt.minus(Duration.ofHours(1)), checkAt);
  }

  private double counted(String result) {
    return meters.counter(OrphanCheckWorker.METRIC, "result", result).count();
  }

  private PhotoFiles files(String name) {
    return new PhotoFiles(prefix + name + "/original.jpg", prefix + name + "/thumb.jpg");
  }

  private String status(PhotoFiles file) {
    return jdbc.queryForObject(
        "SELECT status FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND dedupe_key = ?",
        String.class,
        "orphan-check:" + file.originalKey());
  }
}
