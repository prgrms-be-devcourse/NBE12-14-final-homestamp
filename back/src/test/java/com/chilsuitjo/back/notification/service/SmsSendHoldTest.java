package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.repository.SmsSendHoldRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/** 전체 신규 문자 보류(#623 전체 보류 계약, V33). 실제 PostgreSQL에서 한 줄 규칙과 푸는 기준을 본다. */
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class SmsSendHoldTest {

  @Autowired private JpaSmsSendHold hold;
  @Autowired private SmsSendHoldRepository holds;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MeterRegistry meters;
  @Autowired private TransactionTemplate transaction;

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM state.sms_send_hold");
  }

  @Test
  void 보류는_한_번에_한_줄이고_시작하면_보류_중이다() {
    assertThat(hold.isHeld()).isFalse();
    assertThat(meters.get("homestamp.sms.send.hold").gauge().value()).isZero();

    assertThat(hold.start(JpaSmsSendHold.Reason.PROVIDER_CONFIG)).isTrue();
    assertThat(hold.start(JpaSmsSendHold.Reason.PROVIDER_CONFIG)).isFalse();

    assertThat(hold.isHeld()).isTrue();
    assertThat(meters.get("homestamp.sms.send.hold").gauge().value()).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM state.sms_send_hold", Long.class))
        .isEqualTo(1);
  }

  @Test
  void 기준_시각_전에_시작한_보류만_풀고_줄은_남긴다() {
    Instant t = Instant.parse("2026-12-01T00:00:00Z");
    start(t);
    assertThat(release(t, t.plusSeconds(60))).isZero();
    assertThat(hold.isHeld()).isTrue();

    assertThat(release(t.plusSeconds(1), t.plusSeconds(60))).isEqualTo(1);
    assertThat(hold.isHeld()).isFalse();

    // 풀린 뒤 다시 멈추면 새 줄이다. 같은 기준 시각을 남겨 두어도 그 뒤에 시작한 보류는 풀리지 않는다
    start(t.plusSeconds(120));
    assertThat(release(t.plusSeconds(1), t.plusSeconds(180))).isZero();
    assertThat(hold.isHeld()).isTrue();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM state.sms_send_hold", Long.class))
        .isEqualTo(2);
  }

  @Test
  void 풀리지_않은_줄을_DB에서도_두_줄로_만들_수_없다() {
    start(Instant.parse("2026-12-01T00:00:00Z"));
    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO state.sms_send_hold (id, reason, started_at)"
                    + " VALUES (pg_catalog.uuidv7(), 'PROVIDER_CONFIG', now())"))
        .hasMessageContaining("uq_sms_send_hold_active");
    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO state.sms_send_hold (id, reason, started_at)"
                    + " VALUES (pg_catalog.uuidv7(), 'OTHER', now())"))
        .hasMessageContaining("ck_sms_send_hold_reason");
  }

  @Test
  void 겹친_보류_시간만_센다() {
    Instant t = Instant.parse("2026-12-01T00:00:00Z");
    start(t);
    release(t.plusSeconds(3600), t.plusSeconds(3600));
    start(t.plusSeconds(7200));

    assertThat(hold.heldBetween(t.minusSeconds(60), t.plusSeconds(1800)))
        .isEqualTo(java.time.Duration.ofMinutes(30));
    assertThat(hold.heldBetween(t, t.plusSeconds(10800)))
        .as("풀린 보류 1시간 + 아직 풀리지 않은 보류는 끝 시각까지 1시간")
        .isEqualTo(java.time.Duration.ofHours(2));
    assertThat(hold.heldBetween(t.plusSeconds(3600), t.plusSeconds(7200))).isZero();
  }

  @Test
  void 보류_상태를_읽지_못하면_보류로_본다() {
    SmsSendHoldRepository broken = mock(SmsSendHoldRepository.class);
    when(broken.existsActive()).thenThrow(new DataAccessResourceFailureException("db down"));
    SimpleMeterRegistry registry = new SimpleMeterRegistry();

    JpaSmsSendHold failing =
        new JpaSmsSendHold(broken, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), registry);

    assertThat(failing.isHeld()).isTrue();
    assertThat(registry.get("homestamp.sms.send.hold.read.failed").counter().count()).isEqualTo(1);
  }

  @Test
  void 푸는_기준_시각이_틀리면_시작하지_않고_비면_아무것도_풀지_않는다() {
    assertThatThrownBy(() -> SmsSendHoldRelease.parse("tomorrow"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(SmsSendHoldRelease.PROPERTY);
    assertThat(SmsSendHoldRelease.parse(" ")).isNull();
    assertThat(SmsSendHoldRelease.parse("2026-12-01T09:00:00Z"))
        .isEqualTo(Instant.parse("2026-12-01T09:00:00Z"));
    Clock now = Clock.fixed(Instant.parse("2026-12-01T09:00:00Z"), ZoneOffset.UTC);
    assertThatThrownBy(() -> new SmsSendHoldRelease(hold, now, "2026-12-01T09:00:01Z"))
        .hasMessageContaining("지금보다 뒤일 수 없어요");
  }

  private void start(Instant at) {
    transaction.executeWithoutResult(s -> holds.startIfNoneActive("PROVIDER_CONFIG", at));
  }

  private int release(Instant before, Instant at) {
    return transaction.execute(s -> holds.releaseStartedBefore(before, at));
  }
}
