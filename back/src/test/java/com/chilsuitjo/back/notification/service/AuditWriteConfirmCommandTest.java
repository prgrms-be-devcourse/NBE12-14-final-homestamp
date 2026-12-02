package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.repository.S3AuditObjectHeads;
import com.chilsuitjo.back.notification.rule.DeletionAuditEntry;
import com.chilsuitjo.back.notification.service.AuditObjectHeads.Head;
import com.chilsuitjo.back.notification.service.AuditObjectHeads.Status;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * 412 운영 확인 명령(#775 8번). 명령이 시험 DB에 따로 붙어, 객체 머리의 체크섬이 기대 해시와 같을 때만 줄을 끝내고 결과마다 확인 기록을 남기는지 본다. S3는
 * 가짜 머리 읽기다.
 */
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class AuditWriteConfirmCommandTest {

  private static final Instant LOGGED_AT = Instant.parse("2000-12-31T23:59:59.5Z");

  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();
  private final List<UUID> writes = new ArrayList<>();
  private final List<String> headKeys = new ArrayList<>();

  private static Level rootLevel;

  // 명령은 같은 JVM에서 자기 컨텍스트를 띄우며 루트 로그 수준을 OFF로 바꾼다(운영에서는 명령 하나 = JVM 하나라 상관없음). 시험 JVM에 그대로
  // 남으면 뒤에 도는 로그 확인 시험(CapturedOutput)이 아무것도 못 받으므로, 이 클래스가 끝나면 원래 수준으로 되돌린다
  @BeforeAll
  static void keepRootLevel() {
    rootLevel = root().getLevel();
  }

  @AfterAll
  static void restoreRootLevel() {
    root().setLevel(rootLevel);
  }

  private static Logger root() {
    return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
  }

  @AfterEach
  void cleanUp() {
    for (UUID id : writes) {
      jdbc.update("DELETE FROM state.outbox WHERE id = ?", id);
    }
  }

  @Test
  void 객체_체크섬이_기대_해시와_같을_때만_줄을_끝내고_근거를_남긴다() {
    UUID log = logRow("SMS_OPT_OUT", "OWNER_VERIFIED", "hmac-secret-value");
    UUID write = writeRow(log, "FAILED");
    String expected = expected(log, "hmac-secret-value");

    int code = run(write, found(expected, true));

    assertThat(code).isZero();
    assertThat(status(write)).isEqualTo("DONE");
    assertThat(out())
        .contains("result=MATCH format=1")
        .contains("key=audit/deletions/2000-12-31/" + log + ".json")
        .contains("expected=" + expected)
        .doesNotContain("hmac-secret-value");
    assertThat(check(write)).containsEntry("result", "MATCH").containsEntry("format", 1);
  }

  @Test
  void 체크섬이_다르면_사고로_종료_4이고_줄은_그대로다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", "WITHDRAWAL", null);
    UUID write = writeRow(log, "FAILED");

    assertThat(run(write, found("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", true)))
        .isEqualTo(AuditWriteConfirmCommand.MISMATCH);

    assertThat(status(write)).isEqualTo("FAILED");
    assertThat(check(write)).containsEntry("result", "MISMATCH").containsEntry("format", null);
  }

  @Test
  void 객체가_없거나_확인할_수_없으면_종료_3이고_줄은_그대로다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", "WITHDRAWAL", null);
    UUID write = writeRow(log, "FAILED");
    String expected = expected(log, null);

    assertThat(run(write, key -> Head.notFound())).isEqualTo(AuditWriteConfirmCommand.UNCONFIRMED);
    assertThat(out()).contains("result=NOT_FOUND");
    // 체크섬 없이 올라간 파일, 멀티파트 합성 체크섬은 본문 해시와 비교할 수 없다
    assertThat(run(write, found(null, false))).isEqualTo(AuditWriteConfirmCommand.UNCONFIRMED);
    assertThat(run(write, found(expected, false))).isEqualTo(AuditWriteConfirmCommand.UNCONFIRMED);
    assertThat(out()).contains("result=UNVERIFIABLE");
    assertThat(run(write, key -> Head.unreadable("S3_403")))
        .isEqualTo(AuditWriteConfirmCommand.UNCONFIRMED);
    assertThat(out()).contains("error=S3_403");

    assertThat(status(write)).isEqualTo("FAILED");
    assertThat(
            jdbc.queryForList(
                "SELECT result FROM log.audit_write_check WHERE outbox_id = ? ORDER BY checked_at",
                String.class,
                write))
        .containsExactly("NOT_FOUND", "UNVERIFIABLE", "UNVERIFIABLE", "UNVERIFIABLE");
  }

  @Test
  void 세션_자격_증명이_없으면_S3를_부르지_않고_확인하지_못함으로_끝난다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", "WITHDRAWAL", null);
    UUID write = writeRow(log, "FAILED");

    assertThat(runWith(write, (region, bucket) -> null))
        .isEqualTo(AuditWriteConfirmCommand.UNCONFIRMED);

    assertThat(out()).contains("result=UNVERIFIABLE").contains("error=NO_SESSION_CREDENTIALS");
    assertThat(headKeys).isEmpty();
    assertThat(status(write)).isEqualTo("FAILED");
  }

  @Test
  void 운영_확인_대기가_아닌_줄은_아무것도_바꾸지_않는다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", "WITHDRAWAL", null);
    UUID pending = writeRow(log, "PENDING");

    assertThat(run(pending, found(expected(log, null), true)))
        .isEqualTo(AuditWriteConfirmCommand.NOT_PENDING);

    assertThat(headKeys).isEmpty();
    assertThat(status(pending)).isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM log.audit_write_check WHERE outbox_id = ?",
                Long.class,
                pending))
        .isZero();
  }

  @Test
  void 머리를_읽는_사이_줄이_바뀌면_맞아도_기록하지_않고_종료_5다() {
    UUID log = logRow("MEMBER_ACKNOWLEDGEMENT", "WITHDRAWAL", null);
    UUID write = writeRow(log, "FAILED");
    String expected = expected(log, null);

    int code =
        run(
            write,
            key -> {
              jdbc.update("UPDATE state.outbox SET status = 'CANCELLED' WHERE id = ?", write);
              return new Head(Status.FOUND, expected, true, "v1", null);
            });

    assertThat(code).isEqualTo(AuditWriteConfirmCommand.NOT_PENDING);
    assertThat(status(write)).isEqualTo("CANCELLED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM log.audit_write_check WHERE outbox_id = ?",
                Long.class,
                write))
        .isZero();
  }

  @Test
  void 전체_객체_체크섬만_비교하고_감사_경로_밖_키는_부르지_않는다() {
    var full =
        software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder()
            .checksumSHA256("abc=")
            .checksumType("FULL_OBJECT")
            .build();
    var composite =
        software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder()
            .checksumSHA256("abc=")
            .checksumType("COMPOSITE")
            .build();
    var untypedParts =
        software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder()
            .checksumSHA256("abc=-3")
            .build();
    var untyped =
        software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder()
            .checksumSHA256("abc=")
            .build();
    var none = software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder().build();
    assertThat(S3AuditObjectHeads.fullObject(full)).isTrue();
    assertThat(S3AuditObjectHeads.fullObject(untyped)).isTrue();
    assertThat(S3AuditObjectHeads.fullObject(composite)).isFalse();
    assertThat(S3AuditObjectHeads.fullObject(untypedParts)).isFalse();
    assertThat(S3AuditObjectHeads.fullObject(none)).isFalse();

    S3AuditObjectHeads heads =
        S3AuditObjectHeads.fromEnvironment(
            Map.of(
                "AWS_ACCESS_KEY_ID", "AKIA",
                "AWS_SECRET_ACCESS_KEY", "secret",
                "AWS_SESSION_TOKEN", "token"),
            "ap-northeast-2",
            "b");
    assertThat(heads.head("photos/x.json").error()).isEqualTo("KEY_OUTSIDE_AUDIT_PATH");
  }

  @Test
  void 인자가_하나가_아니거나_ID가_틀리거나_운영_버킷이_없으면_종료_2다() {
    assertThat(
            AuditWriteConfirmCommand.run(
                new String[] {AuditWriteConfirmCommand.CONFIRM + "=" + UUID.randomUUID(), "--x"},
                stream(out),
                stream(err)))
        .isEqualTo(2);
    assertThat(run("--audit-write-confirm=not-a-uuid", null, true)).isEqualTo(2);
    assertThat(run("--audit-write-confim=" + UUID.randomUUID(), null, true)).isEqualTo(2);
    assertThat(run(AuditWriteConfirmCommand.CONFIRM + "=" + UUID.randomUUID(), null, false))
        .isEqualTo(2);
  }

  @Test
  void 세션_자격_증명은_환경_변수_세_개가_모두_있을_때만_만든다() {
    Map<String, String> full =
        Map.of(
            "AWS_ACCESS_KEY_ID", "AKIA",
            "AWS_SECRET_ACCESS_KEY", "secret",
            "AWS_SESSION_TOKEN", "token");
    assertThat(S3AuditObjectHeads.fromEnvironment(full, "ap-northeast-2", "b")).isNotNull();
    assertThat(
            S3AuditObjectHeads.fromEnvironment(
                Map.of("AWS_ACCESS_KEY_ID", "AKIA", "AWS_SECRET_ACCESS_KEY", "secret"),
                "ap-northeast-2",
                "b"))
        .isNull();
    assertThat(S3AuditObjectHeads.fromEnvironment(Map.of(), "ap-northeast-2", "b")).isNull();
  }

  private AuditObjectHeads found(String checksum, boolean fullObject) {
    return key -> new Head(Status.FOUND, checksum, fullObject, "v1", null);
  }

  private int run(UUID write, AuditObjectHeads heads) {
    return runWith(write, (region, bucket) -> heads);
  }

  private int runWith(
      UUID write, java.util.function.BiFunction<String, String, AuditObjectHeads> heads) {
    return run(
        AuditWriteConfirmCommand.CONFIRM + "=" + write,
        (region, bucket) -> {
          AuditObjectHeads reader = heads.apply(region, bucket);
          return reader == null
              ? null
              : key -> {
                headKeys.add(key);
                return reader.head(key);
              };
        },
        true);
  }

  private int run(
      String command,
      java.util.function.BiFunction<String, String, AuditObjectHeads> heads,
      boolean withBucket) {
    out.reset();
    err.reset();
    HikariDataSource db;
    try {
      db = dataSource.unwrap(HikariDataSource.class);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
    List<String> args =
        new ArrayList<>(
            List.of(
                "--spring.datasource.url=" + db.getJdbcUrl(),
                "--spring.datasource.username=" + db.getUsername(),
                "--spring.datasource.password=" + db.getPassword()));
    if (withBucket) {
      args.add("--app.audit-write.bucket=test-ops");
    }
    return AuditWriteConfirmCommand.compute(
        new String[] {command}, args.toArray(String[]::new), heads, stream(out), stream(err));
  }

  private static PrintStream stream(ByteArrayOutputStream bytes) {
    return new PrintStream(bytes, true, StandardCharsets.UTF_8);
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private String expected(UUID log, String phoneHmac) {
    String kind = phoneHmac == null ? "MEMBER_ACKNOWLEDGEMENT" : "SMS_OPT_OUT";
    String reason = phoneHmac == null ? "WITHDRAWAL" : "OWNER_VERIFIED";
    return new DeletionAuditEntry(
            log, kind, null, reason, phoneHmac, null, null, null, null, LOGGED_AT)
        .expectedChecksums()
        .get(DeletionAuditEntry.FORMAT);
  }

  private UUID logRow(String kind, String reason, String phoneHmac) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO log.deletion_log (id, target_kind, target_id, reason, phone_hmac, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        id,
        kind,
        phoneHmac == null ? UUID.randomUUID() : null,
        reason,
        phoneHmac,
        Timestamp.from(LOGGED_AT));
    return id;
  }

  private UUID writeRow(UUID log, String status) {
    UUID id = UUID.randomUUID();
    writes.add(id);
    jdbc.update(
        "INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (?, 'AUDIT_WRITE', ?, jsonb_build_object('deletionLogId', ?),"
            + " ?, 2, ?, ?, 0)",
        id,
        "audit:" + log,
        log.toString(),
        status,
        Timestamp.from(LOGGED_AT),
        Timestamp.from(LOGGED_AT));
    return id;
  }

  private String status(UUID write) {
    return jdbc.queryForObject("SELECT status FROM state.outbox WHERE id = ?", String.class, write);
  }

  private Map<String, Object> check(UUID write) {
    return jdbc.queryForMap(
        "SELECT result, format FROM log.audit_write_check WHERE outbox_id = ?", write);
  }
}
