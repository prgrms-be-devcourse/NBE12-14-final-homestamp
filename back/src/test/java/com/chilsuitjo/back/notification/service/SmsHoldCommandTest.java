package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
    return SmsHoldCommand.compute(
        new String[] {command},
        new String[] {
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
    // DB 주소를 주지 않아(닿지 못하면 1) 2가 나오면 DB에 붙기 전에 멈춘 것이다
    for (String[] args :
        List.of(
            new String[] {SmsHoldCommand.START, SmsHoldCommand.STATUS},
            new String[] {"--sms-hold-stat"},
            new String[] {SmsHoldCommand.RELEASE, UUID.randomUUID().toString()},
            new String[] {SmsHoldCommand.START, "--sms-hold-foo"},
            new String[] {"--sms-hold-releasex=" + UUID.randomUUID()},
            // 명령 밖 인자: 다른 DB·설정을 가리키면 운영 보류를 다룬 줄 알게 된다
            new String[] {
              SmsHoldCommand.STATUS, "--spring.datasource.url=jdbc:postgresql://x/other"
            },
            new String[] {SmsHoldCommand.START, "--spring.config.location=/tmp/x.yml"},
            // 다른 일회성 명령과 섞어도(#652 --print-phone-hmac) 어느 쪽 명령도 돌지 않는다
            new String[] {SmsHoldCommand.STATUS, "--print-phone-hmac"},
            new String[] {})) {
      assertThat(
              SmsHoldCommand.run(
                  args,
                  new PrintStream(out, true, StandardCharsets.UTF_8),
                  new PrintStream(err, true, StandardCharsets.UTF_8)))
          .as(String.join(" ", args))
          .isEqualTo(2);
    }
    assertThat(jdbc.queryForObject("SELECT count(*) FROM state.sms_send_hold", Long.class))
        .isZero();
  }

  @Test
  void 잘못_친_이름도_앱_기동으로_넘어가지_않고_명령으로_본다() {
    assertThat(SmsHoldCommand.isRequested(new String[] {"--sms-hold-stat"})).isTrue();
    assertThat(SmsHoldCommand.isRequested(new String[] {"--sms-hold-release", "x"})).isTrue();
    assertThat(SmsHoldCommand.isRequested(new String[] {"--spring.profiles.active=prod"}))
        .isFalse();
  }

  @Test
  void DB에_닿지_못하면_실패로_끝나고_보류는_그대로다() {
    run(SmsHoldCommand.START);
    int code =
        SmsHoldCommand.compute(
            new String[] {SmsHoldCommand.RELEASE + "=" + UUID.randomUUID()},
            new String[] {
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
