package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/** 운영자 보류 명령(#639). 시험 DB에 명령이 따로 붙어 걸린 보류만 다루는지 본다. */
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class SmsHoldCommandTest {

  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM state.sms_send_hold");
  }

  private int run(String command) {
    out.reset();
    err.reset();
    HikariDataSource db;
    try {
      db = dataSource.unwrap(HikariDataSource.class);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
    return SmsHoldCommand.run(
        new String[] {
          command,
          "--spring.datasource.url=" + db.getJdbcUrl(),
          "--spring.datasource.username=" + db.getUsername(),
          "--spring.datasource.password=" + db.getPassword()
        },
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8);
  }

  @Test
  void 손으로_시작하면_MANUAL_보류가_한_줄이고_다시_시작해도_그대로다() {
    assertThat(run(SmsHoldCommand.STATUS)).isZero();
    assertThat(out()).contains("보류 없음");

    assertThat(run(SmsHoldCommand.START)).isZero();
    assertThat(out()).contains("보류 시작").contains("MANUAL");
    assertThat(run(SmsHoldCommand.START)).isZero();
    assertThat(out()).contains("이미 보류 중");

    assertThat(jdbc.queryForObject("SELECT count(*) FROM state.sms_send_hold", Long.class))
        .isEqualTo(1);
  }

  @Test
  void 지금_걸린_보류의_ID로만_풀고_오래된_ID로는_새_보류를_풀지_않는다() {
    run(SmsHoldCommand.START);
    UUID old =
        jdbc.queryForObject(
            "SELECT id FROM state.sms_send_hold WHERE released_at IS NULL", UUID.class);
    assertThat(run(SmsHoldCommand.RELEASE + "=" + old)).isZero();

    // 풀린 뒤 설정 오류로 새 보류가 걸렸다. 앞 보류 ID로 다시 풀어도 새 보류는 그대로다
    jdbc.update(
        "INSERT INTO state.sms_send_hold (id, reason, started_at)"
            + " VALUES (pg_catalog.uuidv7(), 'PROVIDER_CONFIG', now())");
    assertThat(run(SmsHoldCommand.RELEASE + "=" + old)).isEqualTo(3);
    assertThat(out()).contains("PROVIDER_CONFIG");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.sms_send_hold WHERE released_at IS NULL", Long.class))
        .isEqualTo(1);
  }

  @Test
  void 인자가_틀리면_DB에_닿지_않고_멈춘다() {
    assertThat(run(SmsHoldCommand.RELEASE + "=not-an-id")).isEqualTo(2);
    assertThat(
            SmsHoldCommand.run(
                new String[] {SmsHoldCommand.START, SmsHoldCommand.STATUS},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)))
        .isEqualTo(2);
  }

  @Test
  void DB에_닿지_못하면_실패로_끝나고_보류는_그대로다() {
    run(SmsHoldCommand.START);
    int code =
        SmsHoldCommand.run(
            new String[] {
              SmsHoldCommand.RELEASE + "=" + UUID.randomUUID(),
              "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
              "--spring.datasource.hikari.initialization-fail-timeout=1"
            },
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    assertThat(code).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.sms_send_hold WHERE released_at IS NULL", Long.class))
        .isEqualTo(1);
  }
}
