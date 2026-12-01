package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.SolapiClient;
import com.chilsuitjo.back.notification.rule.VerificationSendResult;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 솔라피 인증 문자 발송기(NOTI-11, {@code app.sms.mode=solapi}). 아웃박스를 쓰지 않고 바로 한 번 보낸다(04 4-2). 인증번호 원문과 번호는
 * 이 호출 안에서만 쓰고 저장·로그에 남기지 않는다. 자동으로 다시 보내지 않는다.
 *
 * <ul>
 *   <li>접수 → {@code SENT}
 *   <li>받았는지 모름(응답 시간 초과, 5xx, 요청 전체 4xx 등) → {@code UNKNOWN}: 실제로 갔을 수 있어 보낸 것으로 센다(06 ACC-1j)
 *   <li>거절(호출 한도, 등록 실패) → {@code FAILED}: 업체가 받지 않은 것이 확실해 auth가 인증 행을 지우고 세지 않는다
 *   <li>나가지 않음(연결 실패, 요청을 만들지 못함) → {@code NOT_SENT}: auth는 {@code FAILED}와 같이 다루고, 이 시도에 센 전체
 *       한도({@code sms-total})도 되돌린다
 * </ul>
 */
@Service
@ConditionalOnProperty(name = "app.sms.mode", havingValue = "solapi")
public class SolapiVerificationSmsSender implements VerificationSmsSender {

  private final SolapiClient client;
  private final SmsSendHold sendHold;

  public SolapiVerificationSmsSender(SolapiClient client) {
    this(client, SmsSendHold.NEVER);
  }

  @org.springframework.beans.factory.annotation.Autowired
  public SolapiVerificationSmsSender(SolapiClient client, SmsSendHold sendHold) {
    this.client = client;
    this.sendHold = sendHold;
  }

  @Override
  public VerificationSendResult send(String phone, String code) {
    return deliver(phone, text(code));
  }

  /** 결과 나누기는 인증 문자와 같다(#261 합의: 설정 오류·범위 밖은 나가지 않음, 그 밖의 거절은 실패). */
  @Override
  public VerificationSendResult sendAccountSecurity(String phone) {
    return deliver(phone, PASSWORD_CHANGED_TEXT);
  }

  private VerificationSendResult deliver(String phone, String text) {
    return switch (client.send(phone, text, Map.of())) {
      case SolapiClient.Accepted accepted -> VerificationSendResult.SENT;
      case SolapiClient.Unknown unknown -> VerificationSendResult.UNKNOWN;
      case SolapiClient.NotSent notSent -> VerificationSendResult.NOT_SENT;
      // 범위 밖은 인증번호를 만들기 전에 거르므로 여기 오면 빈틈이다. 나가지 않았으니 부르는 쪽이 sms-total을 되돌린다(인증 문자는 인증 행도 지움)
      case SolapiClient.OutOfScope outOfScope -> VerificationSendResult.NOT_SENT;
      // 설정 오류는 인증·권한 단계 거절이라 업체 비용도 받는 사람에게 간 것도 없다: 나가지 않음으로 sms-total을 되돌린다(#623 A 답)
      case SolapiClient.Refused refused when refused.kind() == SolapiClient.RefusalKind.CONFIG -> {
        startHold();
        yield VerificationSendResult.NOT_SENT;
      }
      case SolapiClient.Refused refused -> VerificationSendResult.FAILED;
    };
  }

  /** 설정 오류면 전체 보류를 시작한다(#639). 실패해도 이 인증 문자의 결과(나가지 않음)는 그대로다. */
  private void startHold() {
    try {
      sendHold.startForProviderConfig();
    } catch (RuntimeException e) {
      org.slf4j.LoggerFactory.getLogger(SolapiVerificationSmsSender.class)
          .error("설정 오류인데 전체 문자 보류를 시작하지 못함: error={}", e.getClass().getName());
    }
  }

  /** 계정 보안 문자 본문(임시, 문구는 08에서 정하면 바꾼다). 번호·이름·시각을 넣지 않는다. */
  static final String PASSWORD_CHANGED_TEXT = "[홈스탬프] 비밀번호가 바뀌었어요. 직접 바꾸지 않았다면 바로 비밀번호를 재설정해 주세요.";

  /** 인증 문자 본문(임시, 문구는 08에서 정하면 바꾼다). 번호·이름을 넣지 않는다. */
  static String text(String code) {
    return "[홈스탬프] 인증번호는 " + code + "이에요. 5분 안에 입력해 주세요.";
  }
}
