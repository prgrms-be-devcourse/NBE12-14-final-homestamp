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
import org.springframework.transaction.PlatformTransactionManager;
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
    release(t.plusSeconds(3600));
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
        new JpaSmsSendHold(
            broken,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            registry,
            mock(PlatformTransactionManager.class));

    assertThat(failing.isHeld()).isTrue();
    assertThat(registry.get("homestamp.sms.send.hold.read.failed").counter().count()).isEqualTo(1);
  }

  @Test
  void 설정_오류_보류를_저장하지_못하면_이_앱만_보류로_보고_저장될_때까지_다시_저장한다() {
    SmsSendHoldRepository flaky = mock(SmsSendHoldRepository.class);
    when(flaky.existsActive()).thenReturn(false);
    when(flaky.startIfNoneActive(
            org.mockito.ArgumentMatchers.eq("PROVIDER_CONFIG"), org.mockito.ArgumentMatchers.any()))
        .thenThrow(new DataAccessResourceFailureException("db down"))
        .thenThrow(new DataAccessResourceFailureException("db down"))
        .thenReturn(1);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    JpaSmsSendHold local =
        new JpaSmsSendHold(
            flaky,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            registry,
            mock(PlatformTransactionManager.class));

    local.startForProviderConfig();

    // 저장하지 못했지만 이 앱은 보류다(업체를 다시 부르지 않음). 전체 보류로는 치지 않는다
    assertThat(registry.get("homestamp.sms.send.hold.unsaved").gauge().value()).isEqualTo(1);
    assertThat(local.isHeld()).isTrue();
    assertThat(registry.get("homestamp.sms.send.hold.start.failed").counter().count()).isEqualTo(2);
    // 세 번째 저장이 되면 DB 보류로 넘어가고 이 앱만의 기억은 지운다
    assertThat(local.isHeld()).isTrue();
    assertThat(registry.get("homestamp.sms.send.hold.unsaved").gauge().value()).isZero();
    org.mockito.Mockito.verify(flaky, org.mockito.Mockito.times(3))
        .startIfNoneActive(
            org.mockito.ArgumentMatchers.eq("PROVIDER_CONFIG"), org.mockito.ArgumentMatchers.any());
  }

  private void start(Instant at) {
    transaction.executeWithoutResult(s -> holds.startIfNoneActive("PROVIDER_CONFIG", at));
  }

  private void release(Instant at) {
    jdbc.update(
        "UPDATE state.sms_send_hold SET released_at = ? WHERE released_at IS NULL",
        java.sql.Timestamp.from(at));
  }
}
