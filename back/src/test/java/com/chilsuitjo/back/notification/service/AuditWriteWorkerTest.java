package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.service.AuditWriteOutbox.Claimed;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 삭제 기록 옮겨 쓰기 작업자(#775 8번). 실제 PostgreSQL과 DB 함수 {@code log.deletion_audit_entry}로 줄 상태가 운영 버킷 쓰기
 * 결과와 맞는지 본다. 운영 버킷은 {@code If-None-Match: *}처럼 같은 키를 덮어쓰지 않는 가짜다. 시각을 2001년으로 두어 다른 테스트가 남긴 줄을 꺼내지
 * 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class AuditWriteWorkerTest {

  private static final Instant NOW = Instant.parse("2001-01-01T03:00:00.123456Z");
  private static final Instant LOGGED_AT = Instant.parse("2000-12-31T23:59:59.5Z");

  @Autowired private AuditWriteOutbox writes;
  @Autowired private AuditWriteWorker worker;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;
  @Autowired private MeterRegistry meters;

  private final Bucket bucket = new Bucket();
  private final List<UUID> writeIds = new ArrayList<>();

  /** 같은 키가 있으면 쓰지 않고 있음을 돌려주는 가짜 운영 버킷. */
  static final class Bucket implements DeletionAuditFiles {
    final Map<String, String> objects = new LinkedHashMap<>();
    int calls;

    @Override
    public Result create(String key, byte[] body) {
      calls++;
      if (objects.containsKey(key)) {
        return Result.ALREADY_EXISTS;
      }
      objects.put(key, new String(body, StandardCharsets.UTF_8));
      return Result.CREATED;
    }
  }

  @AfterEach
  void cleanUp() {
    worker.clearStoreBackoff();
    for (UUID id : writeIds) {
      jdbc.update("DELETE FROM state.outbox WHERE id = ?", id);
    }
  }

  @Test
  void 수신_거부_해제_기록을_기록_날짜_키로_쓰고_만든_뒤에만_끝남이_된다() {
    UUID log = logRow("SMS_OPT_OUT", null, "OWNER_VERIFIED", "hmac-abc");
    UUID write = writeRow(log, NOW);

    assertThat(worker.runOnce(bucket, () -> NOW)).isEqualTo(new AuditWriteWorker.Result(1, 0, 0));

    String key = "audit/deletions/2000-12-31/" + log + ".json";
    assertThat(bucket.objects).containsOnlyKeys(key);
    assertThat(bucket.objects.get(key))
        .isEqualTo(
            "{\"format\":1,\"id\":\""
                + log
                + "\",\"targetKind\":\"SMS_OPT_OUT\",\"targetId\":null,\"reason\":\"OWNER_VERIFIED\","
                + "\"phoneHmac\":\"hmac-abc\",\"chainRoomId\":null,\"roomSeq\":null,\"prevHash\":null,"
                + "\"actionHash\":null,\"createdAt\":\"2000-12-31T23:59:59.500Z\"}");
    assertThat(status(write)).isEqualTo("DONE");
    assertThat(worker.runOnce(bucket, () -> NOW.plusSeconds(3600)).written()).isZero();
  }

  @Test
  void 수신_거부가_아닌_기록은_HMAC을_담지_않고_체인_칸은_16진수로_담는다() {
    UUID log = UUID.randomUUID();
    UUID room = UUID.randomUUID();
    UUID action = UUID.randomUUID();
    byte[] prev = new byte[32];
    byte[] hash = new byte[32];
    hash[31] = (byte) 0xab;
    jdbc.update(
        "INSERT INTO log.deletion_log (id, target_kind, target_id, reason, phone_hmac, chain_room_id,"
            + " room_seq, prev_hash, action_hash, created_at) VALUES (?, 'ACTION', ?, 'WITHDRAWAL',"
            + " 'must-not-leak', ?, 7, ?, ?, ?)",
        log,
        action,
        room,
        prev,
        hash,
        Timestamp.from(LOGGED_AT));
    writeRow(log, NOW);

    worker.runOnce(bucket, () -> NOW);

    String body = bucket.objects.values().iterator().next();
    assertThat(body)
        .contains("\"phoneHmac\":null")
        .doesNotContain("must-not-leak")
        .contains("\"chainRoomId\":\"" + room + "\"")
        .contains("\"roomSeq\":7")
        .contains("\"prevHash\":\"" + HexFormat.of().formatHex(prev) + "\"")
        .contains("\"actionHash\":\"" + HexFormat.of().formatHex(hash) + "\"");
  }

  @Test
  void 쓰기가_실패하면_끝남으로_적지_않고_다시_시도해_쓴다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null);
    UUID write = writeRow(log, NOW);
    DeletionAuditFiles down =
        (k, b) -> {
          throw new IllegalStateException("S3 down");
        };

    assertThat(worker.runOnce(down, () -> NOW)).isEqualTo(new AuditWriteWorker.Result(0, 0, 1));
    assertThat(status(write)).isEqualTo("PENDING");
    assertThat(nextAttemptAt(write)).isEqualTo(NOW.plus(Duration.ofMinutes(1)));

    worker.clearStoreBackoff();
    assertThat(worker.runOnce(bucket, () -> NOW.plusSeconds(30)).written()).isZero();
    assertThat(worker.runOnce(bucket, () -> NOW.plusSeconds(60)).written()).isEqualTo(1);
    assertThat(status(write)).isEqualTo("DONE");
  }

  @Test
  void 만든_뒤_끝냄을_적지_못하면_다시_꺼낸_시도의_412는_끝남이_아니라_운영_확인_대기다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null);
    UUID write = writeRow(log, NOW);
    // 앞선 작업자가 가져가 파일을 만들고 끝냄을 적기 전에 멈췄다
    Claimed claimed =
        transaction.execute(s ->
            writes.lockDue(NOW, 1).stream()
                .map(d -> writes.claim(d, NOW))
                .flatMap(Optional::stream)
                .findFirst()
                .orElseThrow());
    bucket.create(claimed.entry().orElseThrow().objectKey(), claimed.entry().get().fileBody());

    // stale-after(10분) 전에는 다시 꺼내지 않는다
    assertThat(worker.runOnce(bucket, () -> NOW.plus(Duration.ofSeconds(599))))
        .isEqualTo(new AuditWriteWorker.Result(0, 0, 0));
    assertThat(status(write)).isEqualTo("SENDING");

    Instant later = NOW.plus(Duration.ofMinutes(10));
    assertThat(worker.runOnce(bucket, () -> later)).isEqualTo(new AuditWriteWorker.Result(0, 1, 0));
    assertThat(status(write)).isEqualTo("FAILED");
    assertThat(bucket.objects).hasSize(1);
    assertThat(worker.runOnce(bucket, () -> later.plusSeconds(3600)).exists()).isZero();
  }

  @Test
  void 첫_시도라도_같은_키에_다른_파일이_있으면_덮어쓰지_않고_운영_확인_대기다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null);
    UUID write = writeRow(log, NOW);
    String key = "audit/deletions/2000-12-31/" + log + ".json";
    bucket.objects.put(key, "{\"other\":true}");
    double before = meters.get("homestamp.audit.write.exists").gauge().value();

    assertThat(worker.runOnce(bucket, () -> NOW).exists()).isEqualTo(1);

    assertThat(status(write)).isEqualTo("FAILED");
    assertThat(bucket.objects.get(key)).isEqualTo("{\"other\":true}");
    assertThat(meters.get("homestamp.audit.write.exists").gauge().value()).isEqualTo(before + 1);
  }

  @Test
  void 줄과_기록이_맞지_않으면_쓰지_않고_retry_max_뒤로_미룬다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null);
    UUID write = UUID.randomUUID();
    writeIds.add(write);
    jdbc.update(
        "INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (?, 'AUDIT_WRITE', ?, jsonb_build_object('deletionLogId', ?),"
            + " 'PENDING', 0, ?, ?, 0)",
        write,
        "audit:" + UUID.randomUUID(),
        log.toString(),
        Timestamp.from(NOW),
        Timestamp.from(NOW));

    assertThat(worker.runOnce(bucket, () -> NOW)).isEqualTo(new AuditWriteWorker.Result(0, 0, 1));

    assertThat(bucket.calls).isZero();
    assertThat(status(write)).isEqualTo("PENDING");
    assertThat(nextAttemptAt(write)).isEqualTo(NOW.plus(Duration.ofHours(1)));
  }

  @Test
  @Timeout(30)
  void 다른_작업자가_잡은_줄은_꺼내지_않는다() throws Exception {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null);
    UUID write = writeRow(log, NOW);
    var locked = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    Thread other =
        new Thread(() ->
            transaction.executeWithoutResult(s -> {
              jdbc.queryForObject(
                  "SELECT id FROM state.outbox WHERE id = ? FOR UPDATE", UUID.class, write);
              locked.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }));
    other.start();
    locked.await();
    try {
      assertThat(worker.runOnce(bucket, () -> NOW).written()).isZero();
    } finally {
      release.countDown();
      other.join();
    }
    assertThat(status(write)).isEqualTo("PENDING");
  }

  @Test
  void 키가_경로_밖이라는_줄만의_오류는_판_전체를_쉬지_않고_그_줄만_미룬다() {
    UUID first =
        writeRow(logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null), NOW);
    UUID second =
        writeRow(
            logRow("MEMBER_ACKNOWLEDGEMENT", UUID.randomUUID(), "WITHDRAWAL", null),
            NOW.plusMillis(1));
    DeletionAuditFiles rejectsFirst =
        (k, b) -> {
          if (bucket.calls++ == 0) {
            throw new IllegalArgumentException("삭제 기록 경로 밖");
          }
          bucket.objects.put(k, new String(b, StandardCharsets.UTF_8));
          return DeletionAuditFiles.Result.CREATED;
        };

    assertThat(worker.runOnce(rejectsFirst, () -> NOW.plusSeconds(1)))
        .isEqualTo(new AuditWriteWorker.Result(1, 0, 1));
    assertThat(status(first)).isEqualTo("PENDING");
    assertThat(nextAttemptAt(first)).isEqualTo(NOW.plusSeconds(1).plus(Duration.ofHours(1)));
    assertThat(status(second)).isEqualTo("DONE");
  }

  @Test
  void 함수는_쓰는_중이_아니거나_다른_종류이거나_ID_모양이_다른_줄에는_기록을_주지_않는다() {
    UUID log = logRow("SMS_OPT_OUT", null, "OWNER_VERIFIED", "hmac-x");
    UUID done = writeRow(log, NOW);
    jdbc.update("UPDATE state.outbox SET status = 'FAILED' WHERE id = ?", done);
    assertThat(entries(done)).isZero();
    jdbc.update("UPDATE state.outbox SET status = 'SENDING' WHERE id = ?", done);
    assertThat(entries(done)).isEqualTo(1);
    jdbc.update("UPDATE state.outbox SET status = 'DONE' WHERE id = ?", done);
    assertThat(entries(done)).isZero();

    UUID upper = UUID.randomUUID();
    writeIds.add(upper);
    String upperId = log.toString().toUpperCase();
    jdbc.update(
        "INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (?, 'AUDIT_WRITE', ?, jsonb_build_object('deletionLogId', ?),"
            + " 'SENDING', 1, ?, ?, 0)",
        upper,
        "audit:" + upperId,
        upperId,
        Timestamp.from(NOW),
        Timestamp.from(NOW));
    assertThat(entries(upper)).isZero();

    UUID sms = UUID.randomUUID();
    writeIds.add(sms);
    jdbc.update(
        "INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (?, 'SMS', ?, jsonb_build_object('deletionLogId', ?),"
            + " 'SENDING', 1, ?, ?, 0)",
        sms,
        "audit:" + log + ":sms",
        log.toString(),
        Timestamp.from(NOW),
        Timestamp.from(NOW));
    assertThat(entries(sms)).isZero();
  }

  private int entries(UUID write) {
    return jdbc.queryForObject(
        "SELECT count(*)::int FROM log.deletion_audit_entry(?)", Integer.class, write);
  }

  private UUID logRow(String kind, UUID targetId, String reason, String phoneHmac) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO log.deletion_log (id, target_kind, target_id, reason, phone_hmac, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        id,
        kind,
        targetId,
        reason,
        phoneHmac,
        Timestamp.from(LOGGED_AT));
    return id;
  }

  private UUID writeRow(UUID log, Instant at) {
    UUID id = UUID.randomUUID();
    writeIds.add(id);
    jdbc.update(
        "INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (?, 'AUDIT_WRITE', ?, jsonb_build_object('deletionLogId', ?),"
            + " 'PENDING', 0, ?, ?, 0)",
        id,
        "audit:" + log,
        log.toString(),
        Timestamp.from(at),
        Timestamp.from(at));
    return id;
  }

  private String status(UUID write) {
    return jdbc.queryForObject("SELECT status FROM state.outbox WHERE id = ?", String.class, write);
  }

  private Instant nextAttemptAt(UUID write) {
    return jdbc.queryForObject(
            "SELECT next_attempt_at FROM state.outbox WHERE id = ?", Timestamp.class, write)
        .toInstant();
  }
}
