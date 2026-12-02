package com.chilsuitjo.back.action.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.repair.repository.RepairContentDigestSource;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 체인 검증 운영 명령(#749). 명령이 시험 DB에 따로 붙으므로 행동은 커밋해서 쓰고, 끝나면 트리거를 끄고 지운다. 출력 모양·종료 코드와 출력에
 * 사유·payload·주체 값이 없는지 본다.
 */
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ActionChainVerifyCommandTest {

  private static final String REASON = "사유-개인정보-없음-확인";
  private static final String LINE =
      "room=[0-9a-f-]{36} result=(ok|broken|unverifiable) checked=\\d+"
          + " content_checked=\\d+ content_skipped=\\d+"
          + " first_broken_seq=(\\d+|-) kind=([A-Z_]+|-)";

  /** 운영 입구({@code BackApplication})와 같은 내용 지문 포트. */
  private static final List<Function<JdbcTemplate, ContentDigestSource>> SOURCES =
      List.of(RepairContentDigestSource::new);

  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ActionWriter writer;
  @Autowired private PlatformTransactionManager transactionManager;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();
  private final List<UUID> rooms = new ArrayList<>();
  private final List<UUID> members = new ArrayList<>();
  private String role;

  @AfterEach
  void cleanUp() {
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    tx.executeWithoutResult(status -> {
      // 행동·삭제 기록은 트리거가 지우기를 막는다. 시험 DB는 superuser라 트리거를 끄고 지운다
      jdbc.execute("SET LOCAL session_replication_role = replica");
      for (UUID room : rooms) {
        jdbc.update("DELETE FROM record.action WHERE room_record_id = ?", room);
        jdbc.update("DELETE FROM state.action_chain_head WHERE room_record_id = ?", room);
        jdbc.update("DELETE FROM state.room_record WHERE id = ?", room);
      }
      for (UUID member : members) {
        jdbc.update("DELETE FROM state.member WHERE id = ?", member);
      }
    });
    if (role != null) {
      jdbc.execute("DROP OWNED BY " + role);
      jdbc.execute("DROP ROLE " + role);
    }
  }

  @Test
  void 인자가_명령_하나가_아니면_DB에_붙기_전에_2다() {
    assertThat(ActionChainVerifyCommand.run(new String[0], SOURCES, print(out), print(err)))
        .isEqualTo(2);
    assertThat(
            ActionChainVerifyCommand.run(
                new String[] {ActionChainVerifyCommand.ALL, "--spring.datasource.url=jdbc:x"},
                SOURCES,
                print(out),
                print(err)))
        .isEqualTo(2);
    assertThat(run("--verify-chain=not-a-uuid")).isEqualTo(2);
    assertThat(run("--verify-chain-al")).isEqualTo(2);
    assertThat(run("--verify-chain")).isEqualTo(2);
    assertThat(ActionChainVerifyCommand.isRequested(new String[] {"--verify-chain-al"})).isTrue();
  }

  @Test
  void 맞는_호실은_한_줄에_ok와_0이다() {
    UUID room = committedChain(4);

    assertThat(run(ActionChainVerifyCommand.ONE + "=" + room)).isZero();

    assertThat(out().strip())
        .matches(LINE)
        .isEqualTo(
            "room="
                + room
                + " result=ok checked=4 content_checked=0 content_skipped=0 first_broken_seq=- kind=-");
  }

  @Test
  void 사유를_바꾼_호실은_그_번호와_종류를_알리고_3이며_값은_쓰지_않는다() {
    UUID room = committedChain(4);
    tamperCommitted(
        "UPDATE record.action SET reason = '바꾼' WHERE room_record_id = ? AND room_seq = 2", room);

    assertThat(run(ActionChainVerifyCommand.ONE + "=" + room)).isEqualTo(3);

    assertThat(out().strip())
        .matches(LINE)
        .isEqualTo(
            "room="
                + room
                + " result=broken checked=1 content_checked=0 content_skipped=0 first_broken_seq=2 kind=HASH_MISMATCH");
    assertNoValues();
  }

  @Test
  void 모든_호실은_호실마다_한_줄이고_깨진_호실이_있으면_3이다() {
    UUID ok = committedChain(3);
    UUID broken = committedChain(3);
    tamperCommitted(
        "UPDATE state.action_chain_head SET last_hash = ? WHERE room_record_id = ?",
        new byte[32],
        broken);

    assertThat(run(ActionChainVerifyCommand.ALL)).isEqualTo(3);

    List<String> lines = out().lines().toList();
    assertThat(lines).allMatch(line -> line.matches(LINE));
    assertThat(lines)
        .contains(
            "room="
                + ok
                + " result=ok checked=3 content_checked=0 content_skipped=0 first_broken_seq=- kind=-",
            "room="
                + broken
                + " result=broken checked=3 content_checked=0 content_skipped=0 first_broken_seq=3 kind=HEAD_MISMATCH");
    assertNoValues();
  }

  @Test
  void 삭제_기록을_읽지_못하는_계정이면_권한_오류로_1이다() {
    UUID room = committedChain(2);
    // 앱 역할처럼 행동·머리는 읽고 삭제 기록은 읽지 못하는 계정
    role = "verify_no_audit_" + UUID.randomUUID().toString().substring(0, 8);
    jdbc.execute("CREATE ROLE " + role + " LOGIN PASSWORD 'pw'");
    jdbc.execute("GRANT USAGE ON SCHEMA record, state, log TO " + role);
    jdbc.execute("GRANT SELECT ON record.action, state.action_chain_head TO " + role);

    int exit =
        ActionChainVerifyCommand.compute(
            new String[] {ActionChainVerifyCommand.ONE + "=" + room},
            db(role, "pw"),
            SOURCES,
            ActionChainVerifier.DEFAULT_PAGE_SIZE,
            print(out),
            print(err));

    assertThat(exit).isEqualTo(1);
    assertThat(err.toString(StandardCharsets.UTF_8)).contains("읽을 권한이 없어요");
    assertThat(out()).isEmpty();
  }

  private int run(String command) {
    HikariDataSource db = hikari();
    return ActionChainVerifyCommand.compute(
        new String[] {command},
        db(db.getUsername(), db.getPassword()),
        SOURCES,
        2,
        print(out),
        print(err));
  }

  private String[] db(String username, String password) {
    return new String[] {
      "--spring.datasource.url=" + hikari().getJdbcUrl(),
      "--spring.datasource.username=" + username,
      "--spring.datasource.password=" + password
    };
  }

  private HikariDataSource hikari() {
    try {
      return dataSource.unwrap(HikariDataSource.class);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private PrintStream print(ByteArrayOutputStream stream) {
    return new PrintStream(stream, true, StandardCharsets.UTF_8);
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8);
  }

  /** 출력에 사유·payload·주체 키·회원 ID가 없다. */
  private void assertNoValues() {
    String all = out() + err.toString(StandardCharsets.UTF_8);
    assertThat(all).doesNotContain(REASON).doesNotContain("바꾼").doesNotContain("NEED_MORE");
    for (UUID member : members) {
      assertThat(all).doesNotContain(member.toString());
    }
  }

  /** 행동 {@code count}개를 커밋해 쓴 호실. */
  private UUID committedChain(int count) {
    UUID room = UUID.randomUUID();
    UUID member = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        member);
    rooms.add(room);
    members.add(member);
    Actor tenant = Actor.member(member).withSide(PartySide.TENANT);
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    for (int i = 1; i <= count; i++) {
      int n = i;
      tx.executeWithoutResult(status ->
          writer.write(
              new ActionCommand(
                  room,
                  tenant,
                  n == 1 ? ActionType.CREATE_ROOM : ActionType.EDIT_ROOM_INFO,
                  "cmd-" + room + "-" + n,
                  null,
                  null,
                  null,
                  REASON,
                  Map.of("answer", "NEED_MORE")),
              UUID.randomUUID(),
              at.plusSeconds(n)));
    }
    return room;
  }

  private void tamperCommitted(String sql, Object... args) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          jdbc.execute("SET LOCAL session_replication_role = replica");
          jdbc.update(sql, args);
        });
  }
}
