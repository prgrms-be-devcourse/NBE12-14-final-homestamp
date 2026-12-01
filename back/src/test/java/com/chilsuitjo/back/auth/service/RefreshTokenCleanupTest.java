package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.repository.RefreshTokenRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 리프레시 토큰 정리를 실제 DB로 본다(05 {@code refresh_token}, #587). 같은 DB를 다른 테스트와 함께 쓰므로 지운 줄 수는 세지 않고, 이
 * 테스트가 넣은 ID가 남았는지로만 본다. 기준 시각이 2001년이라 실제 시각에 만료되는 다른 테스트의 토큰은 건드리지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class RefreshTokenCleanupTest {

  private static final Instant NOW = Instant.parse("2001-01-01T00:00:00.123456Z");
  private static final Duration TTL = Duration.ofDays(14);

  @Autowired private RefreshTokenRepository tokens;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcTemplate jdbc;

  private UUID member;

  @BeforeEach
  void setUp() {
    member = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        member);
  }

  @Test
  void 만료_시각이_지났거나_같은_토큰만_지우고_만료_전이면_폐기돼도_남긴다() {
    UUID family = UUID.randomUUID();
    UUID expired = token(family, NOW.minusSeconds(1), null, null);
    UUID expiredRevoked = token(family, NOW.minusSeconds(2), NOW.minusSeconds(100), null);
    UUID boundary = token(family, NOW, null, null);
    UUID live = token(family, NOW.plus(1, ChronoUnit.MICROS), null, null);
    // 재사용 감지가 읽는 행: 폐기됐지만 만료 전
    UUID revokedLive = token(UUID.randomUUID(), NOW.plusSeconds(60), NOW.minusSeconds(10), null);

    cleanup(500, 20).purgeExpired();

    assertThat(exists(expired)).isFalse();
    assertThat(exists(expiredRevoked)).isFalse();
    assertThat(exists(boundary)).isFalse();
    assertThat(exists(live)).isTrue();
    assertThat(exists(revokedLive)).isTrue();
    // 토큰만 지운다: 회원 행은 그대로
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.member WHERE id = ?", Integer.class, member))
        .isEqualTo(1);
  }

  /**
   * 탈퇴한 회원의 행은 만료 전이어도 지운다(#775). 그 전 판에 탈퇴했거나 배포 전환 중 이전 판 앱이 처리한 탈퇴는 폐기만 해서 남기 때문이다. 활동 중인 회원의
   * 폐기된 행은 재사용 감지가 읽으므로 그대로다.
   */
  @Test
  void 탈퇴한_회원의_행은_만료_전이어도_사슬째_지운다() {
    UUID gone = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, withdrawn_at, created_at, version)"
            + " VALUES (?, 'WITHDRAWN', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
        gone);
    UUID active = member;
    member = gone;
    UUID family = UUID.randomUUID();
    UUID next = token(family, NOW.plusSeconds(3600), NOW.minusSeconds(5), null);
    UUID previous = token(family, NOW.plusSeconds(60), NOW.minusSeconds(10), next);
    UUID other = token(UUID.randomUUID(), NOW.plus(TTL), NOW.minusSeconds(5), null);
    member = active;
    UUID revokedLive = token(UUID.randomUUID(), NOW.plusSeconds(60), NOW.minusSeconds(10), null);

    assertThat(cleanup(500, 20).purgeExpired()).isEqualTo(3);

    assertThat(exists(next)).isFalse();
    assertThat(exists(previous)).isFalse();
    assertThat(exists(other)).isFalse();
    assertThat(exists(revokedLive)).isTrue();
  }

  @Test
  void 재발급으로_이어진_토큰은_묶음이_작아도_앞에서부터_모두_지운다() {
    UUID family = UUID.randomUUID();
    // 재발급마다 만료를 다시 세서 앞 행이 먼저 만료된다: a → b → c
    UUID c = token(family, NOW.minusSeconds(10), null, null);
    UUID b = token(family, NOW.minusSeconds(20), NOW.minus(TTL).minusSeconds(10), c);
    UUID a = token(family, NOW.minusSeconds(30), NOW.minus(TTL).minusSeconds(20), b);

    cleanup(1, 10).purgeExpired();

    assertThat(exists(a)).isFalse();
    assertThat(exists(b)).isFalse();
    assertThat(exists(c)).isFalse();
  }

  @Test
  void 가리키는_행이_만료_전이면_가리켜지는_행은_지우지_않고_가리키는_행이_만료된_뒤_지운다() {
    UUID family = UUID.randomUUID();
    // 유효 기간 설정을 줄인 경우처럼 다음 행이 앞 행보다 먼저 만료됐다
    UUID next = token(family, NOW.minusSeconds(10), null, null);
    UUID earlier = token(family, NOW.plusSeconds(60), NOW.minusSeconds(30), next);

    cleanup(500, 20).purgeExpired();

    // FK로 막혀 실패하지 않고, 둘 다 남긴다
    assertThat(exists(next)).isTrue();
    assertThat(exists(earlier)).isTrue();

    cleanup(NOW.plusSeconds(60), 500, 20).purgeExpired();

    assertThat(exists(earlier)).isFalse();
    assertThat(exists(next)).isFalse();
  }

  @Test
  void 다시_돌려도_같다() {
    UUID family = UUID.randomUUID();
    UUID next = token(family, NOW.minusSeconds(10), null, null);
    UUID earlier = token(family, NOW.minusSeconds(20), NOW.minusSeconds(30), next);
    UUID live = token(UUID.randomUUID(), NOW.plusSeconds(60), null, null);
    RefreshTokenCleanup cleanup = cleanup(500, 20);
    cleanup.purgeExpired();

    cleanup.purgeExpired();

    assertThat(exists(earlier)).isFalse();
    assertThat(exists(next)).isFalse();
    assertThat(exists(live)).isTrue();
  }

  @Test
  void 같은_토큰으로_온_재발급이_잠근_줄은_기다리지_않고_건너뛰고_그_줄이_가리키는_행도_남긴다() throws Exception {
    UUID family = UUID.randomUUID();
    UUID next = token(family, NOW.minusSeconds(10), null, null);
    UUID locked = token(family, NOW.minusSeconds(20), NOW.minusSeconds(30), next);
    UUID free = token(UUID.randomUUID(), NOW.minusSeconds(5), null, null);
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // 재발급(findByTokenHashForUpdate)처럼 행을 잠근 채 트랜잭션을 열어 둔다
      Future<?> holder =
          pool.submit(() ->
              transaction.executeWithoutResult(status -> {
                jdbc.queryForObject(
                    "SELECT id FROM state.refresh_token WHERE id = ? FOR UPDATE",
                    UUID.class,
                    locked);
                holding.countDown();
                await(release);
              }));
      assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

      // 잠금이나 FK 확인을 기다리면 이 get이 시간 초과로 실패한다
      pool.submit(() -> cleanup(500, 20).purgeExpired()).get(10, TimeUnit.SECONDS);

      assertThat(exists(free)).isFalse();
      assertThat(exists(locked)).isTrue();
      assertThat(exists(next)).isTrue();

      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    cleanup(500, 20).purgeExpired();

    assertThat(exists(locked)).isFalse();
    assertThat(exists(next)).isFalse();
  }

  @Test
  void 묶음_설정이_1보다_작으면_만들지_않는다() {
    assertThatThrownBy(() -> cleanup(0, 1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> cleanup(1, 0)).isInstanceOf(IllegalArgumentException.class);
  }

  private RefreshTokenCleanup cleanup(int batchSize, int maxBatches) {
    return cleanup(NOW, batchSize, maxBatches);
  }

  private RefreshTokenCleanup cleanup(Instant now, int batchSize, int maxBatches) {
    return new RefreshTokenCleanup(
        tokens, transaction, Clock.fixed(now, ZoneOffset.UTC), batchSize, maxBatches);
  }

  private UUID token(UUID family, Instant expiresAt, Instant revokedAt, UUID replacedBy) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.refresh_token
          (id, member_id, family_id, token_hash, expires_at, revoked_at, replaced_by_id, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)
        """,
        id,
        member,
        family,
        "test-" + id,
        Timestamp.from(expiresAt),
        revokedAt == null ? null : Timestamp.from(revokedAt),
        replacedBy,
        Timestamp.from(expiresAt.minus(TTL)));
    return id;
  }

  private boolean exists(UUID id) {
    return jdbc.queryForObject(
            "SELECT count(*) FROM state.refresh_token WHERE id = ?", Integer.class, id)
        == 1;
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
