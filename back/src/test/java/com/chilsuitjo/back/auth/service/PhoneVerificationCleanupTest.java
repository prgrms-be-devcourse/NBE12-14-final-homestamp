package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.repository.PhoneVerificationRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 휴대폰 인증 행 정리를 실제 DB로 본다(05 {@code phone_verification} "하루 뒤 정리", #587). 같은 DB를 다른 테스트와 함께 쓰므로 지운 줄
 * 수는 세지 않고, 이 테스트가 넣은 ID가 남았는지로만 본다. 기준 시각이 2001년이라 실제 시각의 다른 테스트 행은 건드리지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class PhoneVerificationCleanupTest {

  private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

  /** 서울 2001-01-10 09:00. 오늘 하루 창은 서울 2001-01-10 00:00(= 2001-01-09T15:00Z)부터. */
  private static final Instant NOW = Instant.parse("2001-01-10T00:00:00.123456Z");

  private static final Instant START_OF_TODAY = Instant.parse("2001-01-09T15:00:00Z");
  private static final Duration DAY = Duration.ofDays(1);

  @Autowired private PhoneVerificationRepository verifications;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;

  @Test
  void 만료_뒤_하루가_지난_행만_지우고_아직_하루가_안_된_행은_남긴다() {
    String phone = phone();
    UUID stale = verification(phone, NOW.minus(Duration.ofDays(2)), NOW.minus(DAY).minusSeconds(1));
    UUID boundary = verification(phone, NOW.minus(Duration.ofDays(2)), NOW.minus(DAY));
    UUID recent =
        verification(phone, NOW.minus(Duration.ofHours(30)), NOW.minus(DAY).plusSeconds(1));

    cleanup(DAY, 500, 20).purge();

    assertThat(exists(stale)).isFalse();
    assertThat(exists(boundary)).isFalse();
    assertThat(exists(recent)).isTrue();
  }

  @Test
  void 인증_표는_표_만료_뒤_하루가_지나야_지우고_쓸_수_있는_표는_남긴다() {
    String phone = phone();
    UUID usedLongAgo =
        verified(phone, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(2)), true);
    UUID unusedLongAgo =
        verified(phone, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(2)), false);
    UUID usable = verified(phone, NOW.minus(Duration.ofMinutes(5)), NOW.plusSeconds(600), false);

    cleanup(DAY, 500, 20).purge();

    assertThat(exists(usedLongAgo)).isFalse();
    assertThat(exists(unusedLongAgo)).isFalse();
    assertThat(exists(usable)).isTrue();
  }

  @Test
  void 오늘_하루_횟수에_세는_행은_만료가_지나도_남긴다() {
    String phone = phone();
    // 보관 기간을 0으로 두어 오늘 창 조건만 본다
    UUID today = verification(phone, START_OF_TODAY, START_OF_TODAY.plusSeconds(300));
    UUID yesterday =
        verification(phone, START_OF_TODAY.minusSeconds(1), START_OF_TODAY.plusSeconds(299));
    long countedBefore =
        verifications.countByPhoneAndCreatedAtGreaterThanEqual(phone, START_OF_TODAY);

    cleanup(Duration.ZERO, 500, 20).purge();

    assertThat(exists(today)).isTrue();
    assertThat(exists(yesterday)).isFalse();
    assertThat(verifications.countByPhoneAndCreatedAtGreaterThanEqual(phone, START_OF_TODAY))
        .isEqualTo(countedBefore);
  }

  @Test
  void 묶음_크기와_묶음_수만큼만_지우고_남은_줄은_다음_번에_지운다() {
    String phone = phone();
    List<UUID> ids = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      ids.add(
          verification(phone, NOW.minus(Duration.ofDays(5)), NOW.minus(Duration.ofDays(4 - i))));
    }
    PhoneVerificationCleanup small = cleanup(DAY, 1, 2);

    small.purge();

    // 만료가 이른 것부터: 이번에는 두 줄만
    assertThat(exists(ids.get(0))).isFalse();
    assertThat(exists(ids.get(1))).isFalse();
    assertThat(exists(ids.get(2))).isTrue();

    small.purge();

    assertThat(exists(ids.get(2))).isFalse();
  }

  @Test
  void 다시_돌려도_같다() {
    String phone = phone();
    UUID stale = verification(phone, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(2)));
    UUID recent = verification(phone, NOW.minusSeconds(60), NOW.plusSeconds(240));
    PhoneVerificationCleanup cleanup = cleanup(DAY, 500, 20);
    cleanup.purge();

    cleanup.purge();

    assertThat(exists(stale)).isFalse();
    assertThat(exists(recent)).isTrue();
  }

  @Test
  void 다른_요청이_잠근_줄은_기다리지_않고_건너뛰고_다음_번에_지운다() throws Exception {
    String phone = phone();
    UUID locked = verification(phone, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(2)));
    UUID free = verification(phone, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(2)));
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> holder =
          pool.submit(() ->
              transaction.executeWithoutResult(status -> {
                jdbc.queryForObject(
                    "SELECT id FROM state.phone_verification WHERE id = ? FOR UPDATE",
                    UUID.class,
                    locked);
                holding.countDown();
                await(release);
              }));
      assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

      // 잠금을 기다리면 이 get이 시간 초과로 실패한다
      pool.submit(() -> cleanup(DAY, 500, 20).purge()).get(10, TimeUnit.SECONDS);

      assertThat(exists(free)).isFalse();
      assertThat(exists(locked)).isTrue();

      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    cleanup(DAY, 500, 20).purge();

    assertThat(exists(locked)).isFalse();
  }

  @Test
  void 설정이_범위_밖이면_만들지_않는다() {
    assertThatThrownBy(() -> cleanup(Duration.ofSeconds(-1), 1, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> cleanup(DAY, 0, 1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> cleanup(DAY, 1, 0)).isInstanceOf(IllegalArgumentException.class);
  }

  private PhoneVerificationCleanup cleanup(Duration retention, int batchSize, int maxBatches) {
    return new PhoneVerificationCleanup(
        verifications, transaction, Clock.fixed(NOW, ZONE), ZONE, retention, batchSize, maxBatches);
  }

  private UUID verification(String phone, Instant createdAt, Instant expiresAt) {
    return insert(phone, createdAt, expiresAt, null, null);
  }

  private UUID verified(String phone, Instant verifiedAt, Instant ticketExpiresAt, boolean used) {
    return insert(
        phone,
        verifiedAt.minusSeconds(60),
        ticketExpiresAt,
        verifiedAt,
        used ? verifiedAt.plusSeconds(60) : null);
  }

  private UUID insert(
      String phone, Instant createdAt, Instant expiresAt, Instant verifiedAt, Instant consumedAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.phone_verification
          (id, phone, purpose, code_hash, expires_at, verified_at, consumed_at, created_at, version)
        VALUES (?, ?, 'SIGNUP', 'test-hash', ?, ?, ?, ?, 0)
        """,
        id,
        phone,
        Timestamp.from(expiresAt),
        verifiedAt == null ? null : Timestamp.from(verifiedAt),
        consumedAt == null ? null : Timestamp.from(consumedAt),
        Timestamp.from(createdAt));
    return id;
  }

  private boolean exists(UUID id) {
    return jdbc.queryForObject(
            "SELECT count(*) FROM state.phone_verification WHERE id = ?", Integer.class, id)
        == 1;
  }

  private static String phone() {
    return "0109" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
