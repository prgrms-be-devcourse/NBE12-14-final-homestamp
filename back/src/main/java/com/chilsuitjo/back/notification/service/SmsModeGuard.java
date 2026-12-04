package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.rule.SmsMode;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 문자 방식({@link SmsMode}, {@code app.sms.mode})을 빈을 만들기 전에 검사한다(decisions 2026-11-25 운영 문자 모드). 다음이면
 * 기동하지 않는다.
 *
 * <ul>
 *   <li>값이 없거나 모르는 값: 다른 방식(가짜·disabled)으로 조용히 바꾸지 않는다
 *   <li>{@code solapi}인데 연결 설정({@code app.sms.solapi.*})이 없거나 틀림: 키·비밀·발신번호가 비었거나, 주소가 http(s) 주소
 *       하나가 아니거나, prod에서 공식 주소({@code https://api.solapi.com}, 고정 IP용 {@code
 *       https://api-static.solapi.com})가 아님
 *   <li>prod에서 {@code fake}: 보내지 않은 문자를 보낸 것({@code SENT})으로 남기게 된다
 *   <li>가짜 업체 시험 표시({@code app.sms.solapi.fake-target})가 {@code true}가 아니거나, 표시가 있는데 주소가 이 EC2의
 *       Docker 브리지 안 가짜 업체({@code http://172.17.0.1:18998})가 아님
 * </ul>
 *
 * <p>가짜 업체 시험(기존 AWS 부하 시험): 앱 안의 가짜 발송기가 아니라 실제와 같은 {@code SolapiClient} HTTP 경로로 보내고, 받는 쪽만 같은
 * EC2의 {@code infra/load/fake_solapi.py}로 바꾼다. 표시가 없으면 검사는 이전과 같다(공식 주소만). 표시가 있으면 공식 주소를 포함한 다른
 * 주소는 모두 거절해서, 가짜 업체가 멈춰도 실제 업체로 넘어가지 않는다(주소는 하나뿐이고 대체 주소가 없다). 시험 중 받는 범위 {@code all}은 SSM이 표시와
 * 함께일 때만 넣는다({@code SsmAppParameterMapper}). 시험 번호를 운영 허용 목록에 넣지 않으려는 것이고, 표시가 있으면 주소가 가짜 업체 하나뿐이라
 * {@code all}이어도 실제 업체로 나가지 않는다.
 *
 * <p>빈 후처리기 단계에서 검사해서, 문자 부품이 없어 {@code OutboxWorker}를 못 만드는 알기 어려운 오류보다 먼저 이유를 말하고 멈춘다. 오류 문구에 설정
 * 값을 그대로 넣지 않는다.
 */
@Configuration(proxyBeanMethods = false)
public class SmsModeGuard {

  private static final Logger log = LoggerFactory.getLogger(SmsModeGuard.class);

  @Bean
  static BeanFactoryPostProcessor smsModeCheck(Environment environment) {
    return beanFactory -> check(environment);
  }

  /** 검사를 통과한 방식. 통과하지 못하면 {@link IllegalStateException}. */
  static SmsMode check(Environment environment) {
    String raw = environment.getProperty(SmsMode.PROPERTY);
    if (raw == null || raw.isBlank()) {
      throw new IllegalStateException(
          "문자 방식(app.sms.mode)이 없어 시작하지 않는다. local·test는 fake, prod는 disabled 또는 solapi");
    }
    SmsMode mode =
        SmsMode.parse(raw)
            .orElseThrow(() ->
                new IllegalStateException("문자 방식(app.sms.mode)은 fake·disabled·solapi 중 하나다(소문자)"));
    if (mode == SmsMode.SOLAPI) {
      checkSolapi(environment);
    }
    if (mode == SmsMode.FAKE && environment.acceptsProfiles(Profiles.of("prod"))) {
      throw new IllegalStateException(
          "prod에서는 가짜 문자(app.sms.mode=fake)로 시작하지 않는다. 연동 전에는 disabled");
    }
    return mode;
  }

  static final String SOLAPI_BASE_URL = "app.sms.solapi.base-url";
  static final List<String> SOLAPI_SECRETS =
      List.of("app.sms.solapi.api-key", "app.sms.solapi.api-secret", "app.sms.solapi.sender");

  /** prod에서 받는 업체 주소. 키로 서명한 요청이 다른 곳으로 가지 않게 정해 둔다(공식 문서 start: 고정 IP용 주소 포함). */
  static final Set<String> PROD_SOLAPI_HOSTS = Set.of("api.solapi.com", "api-static.solapi.com");

  /** 가짜 업체 시험 표시(SSM 선택 키). 값은 정확히 true만 받는다. */
  static final String FAKE_TARGET = "app.sms.solapi.fake-target";

  /** 가짜 업체를 둘 수 있는 유일한 곳: 앱 컨테이너가 닿는 이 EC2의 Docker 기본 브리지 게이트웨이(2026-12-03 확인 172.17.0.1/16). */
  static final String FAKE_HOST = "172.17.0.1";

  /** 가짜 업체 포트. 기존 시험(infra/load README, QA)과 같은 하나로 고정한다. */
  static final int FAKE_PORT = 18998;

  static final String DELIVERY_POLLER = "app.delivery.poller.enabled";

  private static final Pattern SENDER = Pattern.compile("[0-9]{8,11}");

  /** 운영 문자 범위(#588, {@link SmsRecipientScope}). */
  static final String RECIPIENTS = "app.sms.solapi.recipients";

  static final String RECIPIENTS_TEAM_ONLY = "team-only";
  static final String RECIPIENTS_ALL = "all";

  /** {@code team-only}의 허용 번호 HMAC 목록(쉼표로 나눔, SSM SecureString). */
  static final String ALLOWLIST = "app.sms.solapi.allowlist";

  private static final Pattern HMAC = Pattern.compile("[0-9a-f]{64}");

  /** 허용 목록 값을 나눈다. 형식이 틀린 칸이 하나라도 있으면 예외(값은 문구에 넣지 않음). */
  static Set<String> allowlist(String raw) {
    Set<String> values = new HashSet<>();
    if (raw == null) {
      return values;
    }
    for (String part : raw.split(",")) {
      String value = part.trim();
      if (value.isEmpty()) {
        continue;
      }
      if (!HMAC.matcher(value).matches()) {
        throw new IllegalStateException("운영 문자 허용 목록은 번호 HMAC(소문자 hex 64자)만 받는다: " + ALLOWLIST);
      }
      values.add(value);
    }
    return values;
  }

  /** 값은 문구에 넣지 않고 설정 이름만 넣는다. */
  private static void checkSolapi(Environment environment) {
    for (String key : SOLAPI_SECRETS) {
      String value = environment.getProperty(key);
      if (value == null || value.isBlank()) {
        throw new IllegalStateException("솔라피 설정이 없어 시작하지 않는다: " + key);
      }
    }
    if (!SENDER.matcher(environment.getProperty("app.sms.solapi.sender")).matches()) {
      throw new IllegalStateException("솔라피 발신번호는 숫자 8~11자리다: app.sms.solapi.sender");
    }
    String raw = environment.getProperty(SOLAPI_BASE_URL);
    URI uri;
    try {
      uri = raw == null ? null : new URI(raw);
    } catch (URISyntaxException e) {
      uri = null;
    }
    boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
    String fakeTarget = environment.getProperty(FAKE_TARGET);
    if (fakeTarget != null) {
      if (!"true".equals(fakeTarget)) {
        throw new IllegalStateException("가짜 업체 시험 표시는 true만 받는다: " + FAKE_TARGET);
      }
      checkFakeTarget(uri);
      log.warn("가짜 업체 시험 중: 문자는 실제 솔라피가 아니라 이 EC2의 가짜 업체로 간다({})", FAKE_TARGET);
      checkPoller(environment, prod);
      checkRecipients(environment);
      return;
    }
    if (uri == null
        || uri.getHost() == null
        || !("https".equals(uri.getScheme()) || (!prod && "http".equals(uri.getScheme())))
        || uri.getRawUserInfo() != null
        || !(uri.getRawPath() == null || uri.getRawPath().isEmpty())
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      throw new IllegalStateException(
          "솔라피 주소는 경로 없는 https 주소 하나다(local·test만 http): " + SOLAPI_BASE_URL);
    }
    if (prod && (uri.getPort() != -1 || !PROD_SOLAPI_HOSTS.contains(uri.getHost()))) {
      throw new IllegalStateException("prod 솔라피 주소는 공식 주소만 받는다: " + SOLAPI_BASE_URL);
    }
    // prod에서 솔라피면 아웃박스 작업자와 상관없이 전달 결과 조회가 꼭 돌아야 한다(#653 A 답). 꺼져 있으면 이미 업체에 넘긴(SENT) 통지가 전달됨도,
    // 결과 없이 기한 지남도 되지 않아 요청이 기다림·실패 어느 쪽으로도 끝나지 않는다. 아웃박스를 켰다 끈 판에도 SENT 줄은 남는다. 업무 문자를 멈추는
    // 길은 결과 조회를 끄는 것이 아니라 전체 신규 문자 보류(#639)이고, 보류 중에도 결과 조회는 돈다. 조회할 SENT 줄이 없으면(인증 문자만 쓰는 단계)
    // 켜 두는 비용은 거의 없다. 값은 정확히 true만 받는다
    checkPoller(environment, prod);
    checkRecipients(environment);
  }

  private static void checkPoller(Environment environment, boolean prod) {
    if (prod && !"true".equals(environment.getProperty(DELIVERY_POLLER))) {
      throw new IllegalStateException("prod에서 솔라피를 쓰려면 전달 결과 조회가 켜져 있어야 시작한다: " + DELIVERY_POLLER);
    }
  }

  /** 가짜 업체 주소는 {@code http://172.17.0.1:18998} 하나다. 사용자 정보·경로·쿼리·조각이 붙으면 거절한다. */
  private static void checkFakeTarget(URI uri) {
    if (uri == null
        || !"http".equals(uri.getScheme())
        || !FAKE_HOST.equals(uri.getHost())
        || uri.getPort() != FAKE_PORT
        || uri.getRawUserInfo() != null
        || !(uri.getRawPath() == null || uri.getRawPath().isEmpty())
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      throw new IllegalStateException(
          "가짜 업체 시험 주소는 http://" + FAKE_HOST + ":" + FAKE_PORT + " 하나다: " + SOLAPI_BASE_URL);
    }
  }

  /**
   * 범위가 없거나 모르는 값이면, {@code team-only}인데 목록이 비었거나 형식이 틀리면 시작하지 않는다(#588). 잘못된 설정이 모두에게 보내기로 바뀌지 않게
   * 기본값을 두지 않는다. {@code all}은 일반 사용자 발송이라 운영 승인 뒤에만 넣는다.
   */
  private static void checkRecipients(Environment environment) {
    String recipients = environment.getProperty(RECIPIENTS);
    if (!RECIPIENTS_TEAM_ONLY.equals(recipients) && !RECIPIENTS_ALL.equals(recipients)) {
      throw new IllegalStateException("운영 문자 범위는 team-only 또는 all이어야 시작한다(소문자): " + RECIPIENTS);
    }
    Set<String> allowlist = allowlist(environment.getProperty(ALLOWLIST));
    if (RECIPIENTS_TEAM_ONLY.equals(recipients) && allowlist.isEmpty()) {
      throw new IllegalStateException("team-only인데 허용 목록이 비어 시작하지 않는다: " + ALLOWLIST);
    }
  }
}
