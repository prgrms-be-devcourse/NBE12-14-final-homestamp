package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.chilsuitjo.back.auth.rule.VerificationPurpose;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.VerificationSmsSender;
import org.junit.jupiter.api.Test;

/**
 * 전체 신규 문자 보류 중 인증 문자(#639): 범위(#588)와 인증번호 발급보다 먼저 거절해 인증 행·하루 횟수·다시 받기 간격(#642)·전체 한도를 쓰지 않는다.
 */
class PhoneVerificationSendHoldTest {

  @Test
  void 보류_중이면_인증번호를_만들지_않고_보내지_않는다() {
    PhoneVerificationService verifications = mock(PhoneVerificationService.class);
    VerificationSmsSender sender = mock(VerificationSmsSender.class);
    PhoneVerificationSendService service =
        new PhoneVerificationSendService(
            verifications,
            sender,
            () -> true,
            phone -> {
              // 보류 → 범위 → 발급 순서: 보류 중이면 범위(허용 목록)도 보지 않는다
              throw new AssertionError("보류 중에는 범위를 보지 않아야 해요");
            });

    assertThatThrownBy(() -> service.send("010-1234-5678", VerificationPurpose.SIGNUP))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.SMS_SEND_FAILED);

    verifyNoInteractions(verifications, sender);
  }
}
