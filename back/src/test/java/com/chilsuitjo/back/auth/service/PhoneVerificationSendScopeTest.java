package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.chilsuitjo.back.auth.rule.VerificationPurpose;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.SmsSendHold;
import com.chilsuitjo.back.notification.service.VerificationSmsSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 운영 문자 범위(#588) 밖 번호의 인증 문자. 인증번호를 만들기 전에 거절해 인증 행·하루 횟수·sms-total을 쓰지 않는다. */
@ExtendWith(OutputCaptureExtension.class)
class PhoneVerificationSendScopeTest {

  private final PhoneVerificationService verifications = mock(PhoneVerificationService.class);
  private final VerificationSmsSender sender = mock(VerificationSmsSender.class);

  @Test
  void 범위_밖_번호는_인증번호를_만들지_않고_기존_SMS_SEND_FAILED로_거절한다(CapturedOutput output) {
    PhoneVerificationSendService service =
        new PhoneVerificationSendService(verifications, sender, SmsSendHold.NEVER, phone -> false);

    assertThatThrownBy(() -> service.send("010-1234-5678", VerificationPurpose.SIGNUP))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).errorCode())
        .isEqualTo(ErrorCode.SMS_SEND_FAILED);
    verifyNoInteractions(verifications, sender);
    assertThat(output.getAll()).doesNotContain("1234-5678").doesNotContain("01012345678");
  }
}
