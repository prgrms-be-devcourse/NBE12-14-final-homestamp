package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.notification.repository.SmsQuotaRepository;
import com.chilsuitjo.back.notification.rule.VerificationSendResult;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 계정 보안 문자의 순서와 결과 처리(#261 합의 7272346989): 보류 → 범위 → {@code sms-total} → 보내기. 비밀번호 변경과 엮인 "커밋 뒤에만"은
 * {@code PasswordControllerTest}가 본다.
 */
class AccountSecuritySmsTest {

  private static final String PHONE = "01011112222";
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  // 서울 2026-12-01 00:30(밤): 밤에도 바로 보내고, 한도는 서울 날짜로 센다
  private static final Instant NIGHT = Instant.parse("2026-11-30T15:30:00Z");
  private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

  private final SmsSendHold hold = mock(SmsSendHold.class);
  private final SmsRecipientScope scope = mock(SmsRecipientScope.class);
  private final SmsQuotaRepository quota = mock(SmsQuotaRepository.class);
  private final VerificationSmsSender sender = mock(VerificationSmsSender.class);

  private final AccountSecuritySms sms =
      new AccountSecuritySms(
          hold,
          scope,
          quota,
          sender,
          mock(PlatformTransactionManager.class),
          Clock.fixed(NIGHT, ZoneOffset.UTC),
          SEOUL,
          40);

  private void open() {
    when(hold.isHeld()).thenReturn(false);
    when(scope.allows(PHONE)).thenReturn(true);
    when(quota.tryCount("sms-total", DAY, 40)).thenReturn(true);
  }

  @Test
  void 밤에도_바로_보내고_서비스_전체_한도만_센다() {
    open();
    when(sender.sendAccountSecurity(PHONE)).thenReturn(VerificationSendResult.SENT);

    sms.passwordChanged(PHONE);

    verify(sender).sendAccountSecurity(PHONE);
    verify(quota).tryCount("sms-total", DAY, 40);
    verify(quota, never()).tryCount(eq("sms:" + PHONE), any(), anyInt());
    verify(quota, never()).giveBack(anyString(), any());
  }

  @Test
  void 인증된_번호가_없으면_아무것도_하지_않는다() {
    sms.passwordChanged(null);

    verifyNoInteractions(hold, scope, quota, sender);
  }

  @Test
  void 보류_중이면_범위도_한도도_보지_않고_보내지_않는다() {
    when(hold.isHeld()).thenReturn(true);

    sms.passwordChanged(PHONE);

    verifyNoInteractions(scope, quota, sender);
  }

  @Test
  void 범위_밖이면_한도를_쓰지_않고_보내지_않는다() {
    when(hold.isHeld()).thenReturn(false);
    when(scope.allows(PHONE)).thenReturn(false);

    sms.passwordChanged(PHONE);

    verifyNoInteractions(quota, sender);
  }

  @Test
  void 한도에_닿았으면_보내지_않는다() {
    when(hold.isHeld()).thenReturn(false);
    when(scope.allows(PHONE)).thenReturn(true);
    when(quota.tryCount("sms-total", DAY, 40)).thenReturn(false);

    sms.passwordChanged(PHONE);

    verifyNoInteractions(sender);
    verify(quota, never()).giveBack(anyString(), any());
  }

  @Test
  void 나가지_않았으면_센_날짜의_한도를_되돌린다() {
    open();
    when(sender.sendAccountSecurity(PHONE)).thenReturn(VerificationSendResult.NOT_SENT);

    sms.passwordChanged(PHONE);

    verify(quota).giveBack("sms-total", DAY);
  }

  @ParameterizedTest
  @EnumSource(
      value = VerificationSendResult.class,
      names = {"FAILED", "UNKNOWN"})
  void 업체가_받았거나_받았을_수_있으면_되돌리지도_다시_보내지도_않는다(VerificationSendResult result) {
    open();
    when(sender.sendAccountSecurity(PHONE)).thenReturn(result);

    sms.passwordChanged(PHONE);

    verify(sender).sendAccountSecurity(PHONE);
    verify(quota, never()).giveBack(anyString(), any());
  }

  @Test
  void 트랜잭션_안에서_부르면_커밋_전이라_보내지_않는다() {
    open();
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      sms.passwordChanged(PHONE);
    } finally {
      TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    verifyNoInteractions(hold, scope, quota, sender);
  }

  @Test
  void 실패해도_예외를_올리지_않는다() {
    when(hold.isHeld()).thenThrow(new IllegalStateException("db down"));

    assertThatCode(() -> sms.passwordChanged(PHONE)).doesNotThrowAnyException();
    verifyNoInteractions(sender);
  }
}
