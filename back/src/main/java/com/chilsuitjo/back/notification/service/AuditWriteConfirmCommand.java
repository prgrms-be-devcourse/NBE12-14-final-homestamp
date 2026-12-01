package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.S3AuditObjectHeads;
import com.chilsuitjo.back.notification.rule.DeletionAuditEntry;
import com.chilsuitjo.back.notification.service.AuditObjectHeads.Head;
import java.io.PrintStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 같은 키의 파일이 이미 있어(412) 운영 확인을 기다리는 삭제 기록 옮겨 쓰기 줄({@code AUDIT_WRITE} {@code FAILED}, #775 8번)을 운영자가
 * 확인하는 일회성 명령. 앱과 같은 이미지·같은 DB 설정(앱 역할)으로 돌리고 웹·작업자·JPA를 띄우지 않는다.
 *
 * <p>{@value #CONFIRM}{@code =<아웃박스 줄 ID>} 하나만 받는다. 운영자가 해시를 넣는 인자는 없다: 명령이 객체 머리를 직접 읽는다.
 *
 * <ol>
 *   <li>DB 함수 {@code log.deletion_audit_failed_entry}로 그 줄의 기록을 읽는다(줄이 {@code FAILED}일 때만). 아니면
 *       아무것도 바꾸지 않고 종료 5
 *   <li>기대 해시: 작업자와 같은 직렬화로 만든 내용의 SHA-256(base64). 지원하는 모양 번호마다 만든다({@link
 *       DeletionAuditEntry#expectedChecksums})
 *   <li>객체 머리: 환경 변수 세 개의 확인 전용 세션 자격 증명으로만 읽는다({@link S3AuditObjectHeads}). 없으면 S3를 부르지 않는다(EC2 웹
 *       역할로 떨어지지 않음)
 *   <li>판정: 전체 객체 체크섬이 기대 해시 하나와 같으면 {@code MATCH} → 같은 트랜잭션에서 확인 기록을 남기고 줄을 {@code FAILED → DONE}.
 *       다르면 {@code MISMATCH}(사고, 줄은 그대로). 객체가 없으면 {@code NOT_FOUND}, 자격 증명·권한·체크섬이 없거나 전체 객체 체크섬이
 *       아니면 {@code UNVERIFIABLE}(줄은 그대로). 결과마다 {@code log.audit_write_check}에 한 줄을 남긴다
 * </ol>
 *
 * <p>출력 한 줄: {@code outbox=<ID> key=<키> result=<결과> format=<n>|- expected=<base64>
 * observed=<base64>|- version=<버전>|-}. 파일 본문·번호 HMAC은 출력하지 않는다.
 *
 * <p>종료 코드: 0 {@code MATCH}(줄 끝냄), 4 {@code MISMATCH}(내용 다름, 사고로 다룸), 3 {@code NOT_FOUND}·{@code
 * UNVERIFIABLE}(확인하지 못함), 5 확인할 줄이 아님(FAILED가 아니거나 그 사이 바뀜, 아무것도 바꾸지 않음), 2 인자·설정 오류, 1 DB 오류.
 */
public final class AuditWriteConfirmCommand {

  public static final String CONFIRM = "--audit-write-confirm";

  /** 이 접두어로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. */
  static final String PREFIX = "--audit-write";

  static final int MATCH = 0;
  static final int MISMATCH = 4;
  static final int UNCONFIRMED = 3;
  static final int NOT_PENDING = 5;

  private AuditWriteConfirmCommand() {}

  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(PREFIX));
  }

  public static int execute(String[] args) {
    return run(args, System.out, System.err);
  }

  /** 운영 입구. 인자는 명령 하나만 받는다(DB 설정 인자를 섞어 다른 DB를 보고도 0으로 끝나지 않게, {@code SmsHoldCommand}와 같은 규칙). */
  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length != 1) {
      err.println("인자는 명령 하나만 받아요: " + CONFIRM + "=<아웃박스 줄 ID> (다른 인자 없이)");
      return 2;
    }
    return compute(
        args,
        new String[0],
        (region, bucket) -> S3AuditObjectHeads.fromEnvironment(System.getenv(), region, bucket),
        out,
        err);
  }

  /**
   * 시험만 DB 연결 인자({@code extraArgs})와 객체 머리 읽기를 바꾼다. {@code heads}가 {@code null}을 주면 자격 증명이 없는 것이다.
   */
  static int compute(
      String[] args,
      String[] extraArgs,
      BiFunction<String, String, AuditObjectHeads> heads,
      PrintStream out,
      PrintStream err) {
    List<String> commands = Arrays.stream(args).filter(a -> a.startsWith(PREFIX)).toList();
    if (commands.size() != 1 || !commands.getFirst().startsWith(CONFIRM + "=")) {
      err.println("명령은 하나만: " + CONFIRM + "=<아웃박스 줄 ID>");
      return 2;
    }
    UUID outboxId;
    try {
      outboxId = UUID.fromString(commands.getFirst().substring((CONFIRM + "=").length()));
    } catch (RuntimeException e) {
      err.println(CONFIRM + "=<아웃박스 줄 ID>의 ID가 올바르지 않아요");
      return 2;
    }
    SpringApplication application =
        new SpringApplicationBuilder(Db.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("logging.level.root=OFF")
            .build();
    try (ConfigurableApplicationContext context = application.run(extraArgs)) {
      String bucket = context.getEnvironment().getProperty("app.audit-write.bucket", "");
      String region = context.getEnvironment().getProperty("photo.s3.region", "ap-northeast-2");
      if (bucket.isBlank()) {
        err.println("운영 버킷 이름(app.audit-write.bucket)이 없어 확인할 수 없어요");
        return 2;
      }
      JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
      TransactionTemplate transaction =
          new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
      Optional<DeletionAuditEntry> found = failedEntry(jdbc, outboxId);
      if (found.isEmpty()) {
        out.println("outbox=" + outboxId + " result=NOT_PENDING (운영 확인 대기 줄이 아니라 바꾸지 않았어요)");
        return NOT_PENDING;
      }
      DeletionAuditEntry entry = found.get();
      String key = entry.objectKey();
      Map<Integer, String> expected = entry.expectedChecksums();
      String current = expected.get(DeletionAuditEntry.FORMAT);
      AuditObjectHeads reader = heads.apply(region, bucket);
      Head head = reader == null ? Head.unreadable("NO_SESSION_CREDENTIALS") : reader.head(key);
      Verdict verdict = judge(head, expected);
      Boolean recorded =
          transaction.execute(status -> {
            // 머리를 읽는 사이 줄이 바뀌었으면(DONE·CANCELLED 등) 어떤 결과도 기록하지 않는다. 잠가서 아래 기록·전이와 같은 상태를 본다
            List<String> now =
                jdbc.queryForList(
                    "SELECT status FROM state.outbox WHERE id = ? AND kind = 'AUDIT_WRITE' FOR UPDATE",
                    String.class,
                    outboxId);
            if (!now.equals(List.of("FAILED"))) {
              status.setRollbackOnly();
              return false;
            }
            jdbc.update(
                """
                INSERT INTO log.audit_write_check
                  (id, outbox_id, deletion_log_id, object_key, result, format, expected_sha256,
                   observed_sha256, version_id, checked_at)
                VALUES (pg_catalog.uuidv7(), ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                outboxId,
                entry.id(),
                key,
                verdict.result(),
                verdict.format(),
                current,
                head.checksumSha256(),
                head.versionId(),
                Timestamp.from(Instant.now()));
            if (!verdict.result().equals("MATCH")) {
              return true;
            }
            int done =
                jdbc.update(
                    "UPDATE state.outbox SET status = 'DONE', version = version + 1"
                        + " WHERE id = ? AND kind = 'AUDIT_WRITE' AND status = 'FAILED'",
                    outboxId);
            if (done != 1) {
              // 그 사이 줄이 바뀌었다. 확인 기록도 남기지 않고 되돌린다
              status.setRollbackOnly();
              return false;
            }
            return true;
          });
      if (!Boolean.TRUE.equals(recorded)) {
        out.println("outbox=" + outboxId + " result=NOT_PENDING (확인하는 사이 줄이 바뀌어 바꾸지 않았어요)");
        return NOT_PENDING;
      }
      out.println(
          "outbox="
              + outboxId
              + " key="
              + key
              + " result="
              + verdict.result()
              + " format="
              + (verdict.format() == null ? "-" : verdict.format())
              + " expected="
              + current
              + " observed="
              + dash(head.checksumSha256())
              + " version="
              + dash(head.versionId())
              + (head.error() == null ? "" : " error=" + head.error()));
      return switch (verdict.result()) {
        case "MATCH" -> MATCH;
        case "MISMATCH" -> MISMATCH;
        default -> UNCONFIRMED;
      };
    } catch (RuntimeException e) {
      err.println("확인하지 못했어요(줄은 그대로): " + e.getClass().getSimpleName());
      return 1;
    }
  }

  /** 판정 결과와 맞은 모양 번호(맞았을 때만). */
  record Verdict(String result, Integer format) {}

  static Verdict judge(Head head, Map<Integer, String> expected) {
    return switch (head.status()) {
      case NOT_FOUND -> new Verdict("NOT_FOUND", null);
      case UNREADABLE -> new Verdict("UNVERIFIABLE", null);
      case FOUND -> {
        if (head.checksumSha256() == null || !head.fullObject()) {
          // 체크섬 없이 올라갔거나 멀티파트라 본문 해시와 비교할 수 없다
          yield new Verdict("UNVERIFIABLE", null);
        }
        yield expected.entrySet().stream()
            .filter(e -> e.getValue().equals(head.checksumSha256()))
            .map(e -> new Verdict("MATCH", e.getKey()))
            .findFirst()
            .orElse(new Verdict("MISMATCH", null));
      }
    };
  }

  private static Optional<DeletionAuditEntry> failedEntry(JdbcTemplate jdbc, UUID outboxId) {
    return jdbc
        .query(
            "SELECT id, target_kind, target_id, reason, phone_hmac, chain_room_id, room_seq,"
                + " prev_hash, action_hash, created_at FROM log.deletion_audit_failed_entry(?)",
            (rs, i) ->
                new DeletionAuditEntry(
                    rs.getObject("id", UUID.class),
                    rs.getString("target_kind"),
                    rs.getObject("target_id", UUID.class),
                    rs.getString("reason"),
                    rs.getString("phone_hmac"),
                    rs.getObject("chain_room_id", UUID.class),
                    rs.getObject("room_seq", Long.class),
                    rs.getBytes("prev_hash"),
                    rs.getBytes("action_hash"),
                    rs.getTimestamp("created_at").toInstant()),
            outboxId)
        .stream()
        .findFirst();
  }

  private static String dash(String value) {
    return value == null ? "-" : value;
  }

  /** DB 연결·JdbcTemplate·트랜잭션만. */
  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class,
    DataSourceTransactionManagerAutoConfiguration.class
  })
  static class Db {}
}
