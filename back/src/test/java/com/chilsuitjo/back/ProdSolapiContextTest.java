package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.config.ssm.SsmConfigParameter;
import com.chilsuitjo.back.global.config.ssm.SsmTestParameterSource;
import com.chilsuitjo.back.notification.repository.DisabledSmsGateway;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.repository.SolapiClient;
import com.chilsuitjo.back.notification.repository.SolapiSettings;
import com.chilsuitjo.back.notification.repository.SolapiSmsGateway;
import com.chilsuitjo.back.notification.service.SolapiVerificationSmsSender;
import com.chilsuitjo.back.notification.service.VerificationSmsSender;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.test.context.ActiveProfiles;

/**
 * 운영 기동 경로 그대로(가짜 SSM → {@code SsmAppParameterMapper} → {@code SmsModeGuard} → 빈) yml prod 값({@code
 * app.sms.mode=solapi}, 범위 {@code all}, 결과 조회·묶음 찾기 켜짐: v0.5 체험 공개 판)과 SSM의 솔라피 SecureString 3개·허용
 * 목록으로 실제 솔라피 구현이 만들어지는지 본다. 모드·범위는 덮지 않고 yml 값을 그대로 쓴다(결과 조회는 아래 속성 설명). 주소는 yml prod 값(공식 주소)이다.
 * 보내기·조회는 부르지 않는다: 아웃박스 작업자를 끄고 전달 결과 조회기는 첫 실행을 한 시간 뒤로 두며, 문자를 만드는 요청을 보내지 않는다. 실제 비밀값은 쓰지 않는다.
 */
@Import(ProdTestSchema.MigratedDatabase.class)
// 사진 파일 삭제 작업자를 켜야 prod가 시작한다(S3DeleteWorkerGuard). 하루 뒤에야 처음 돌아 S3를 부르지 않는다
@SpringBootTest(
    properties = {
      "app.photo-erase.worker.enabled=true",
      "app.photo-erase.worker.interval-ms=86400000",
      "app.outbox.worker.enabled=false",
      // 결과 조회는 yml prod가 켜지만(#653), 시험 클래스패스의 config/application.yml이 모든 시험에서 끈다(운영 jar에는 없음). 그래서
      // 여기서
      // 운영 값으로 다시 켜고, yml prod 값은 아래 시험이 본 파일에서 읽어 본다. 시험 안에서 조회가 돌지 않게 첫 실행은 한 시간 뒤로 둔다
      "app.delivery.poller.enabled=true",
      "app.delivery.poller.initial-delay-ms=3600000"
    })
@ActiveProfiles("prod")
class ProdSolapiContextTest {

  @BeforeAll
  static void provideFakeSsmSettings() {
    List<SsmConfigParameter> parameters = new ArrayList<>(SsmTestParameterSource.validParameters());
    String prefix = "/homestamp/prod/app/";
    parameters.add(
        new SsmConfigParameter(prefix + "app.sms.solapi.api-key", "test-key", "SecureString"));
    parameters.add(
        new SsmConfigParameter(
            prefix + "app.sms.solapi.api-secret", "test-secret", "SecureString"));
    parameters.add(
        new SsmConfigParameter(prefix + "app.sms.solapi.sender", "0212345678", "SecureString"));
    // prod yml의 운영 문자 범위는 all이다. 운영 SSM에는 team-only 판으로 되돌릴 때 쓸 허용 목록이 남아 있어, 있어도 시작하는지 본다(#588)
    parameters.add(
        new SsmConfigParameter(
            prefix + "app.sms.solapi.allowlist",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "SecureString"));
    SsmTestParameterSource.setParameters(parameters);
  }

  @AfterAll
  static void resetFakeSsmSettings() {
    SsmTestParameterSource.reset();
  }

  @Autowired private ApplicationContext context;

  /**
   * v0.5 체험 공개 판의 yml prod 값: 솔라피 + 범위 all + 결과 조회 켜짐, 아웃박스는 기본(켜짐) 그대로, 묶음 ID 찾기(#686)는 켜짐(#684 공개
   * 조건). 시험 속성(아웃박스 끔·결과 조회 켬)과 시험 클래스패스의 {@code config/application.yml}을 빼고, 운영 jar에 들어가는 {@code
   * application.yml}에서 읽은 값을 본다.
   */
  @Test
  void yml_prod는_전체_공개_솔라피이고_결과_조회와_아웃박스와_묶음_찾기를_켠다() {
    ConfigurableEnvironment environment = (ConfigurableEnvironment) context.getEnvironment();
    assertThat(fromYml(environment, "app.sms.mode")).isEqualTo("solapi");
    assertThat(fromYml(environment, "app.sms.solapi.recipients")).isEqualTo("all");
    assertThat(fromYml(environment, "app.delivery.poller.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.outbox.worker.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.sms.solapi.batch-lookup.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.sms.solapi.batch-lookup.lookback")).isNull();
  }

  /**
   * v0.4 릴리스의 yml prod 값: 거주 종료 버튼·공유 그만두기 입구·재통지·미확인·자동 마감 작업자를 켜고, 고아 사진 확인·감사 쓰기는 경보 연결 전이라
   * 기본(꺼짐) 그대로 둔다. 기한 값은 기본값(48h·24h·90d)이다.
   */
  @Test
  void yml_prod는_거주_종료와_공유_입구와_기다림_작업자를_켜고_고아_확인과_감사_쓰기는_끈다() {
    ConfigurableEnvironment environment = (ConfigurableEnvironment) context.getEnvironment();
    assertThat(fromYml(environment, "app.room.end.actions-enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.sharing.entry.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.wait.renotify-worker.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.wait.unconfirmed-worker.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.settlement.autoclose-worker.enabled")).isEqualTo("true");
    assertThat(fromYml(environment, "app.orphan-check.worker.enabled")).isEqualTo("false");
    assertThat(fromYml(environment, "app.audit-write.worker.enabled")).isEqualTo("false");
    assertThat(fromYml(environment, "app.wait.renotify")).isEqualTo("48h");
    assertThat(fromYml(environment, "app.wait.unconfirmed")).isEqualTo("24h");
    assertThat(fromYml(environment, "app.settlement.autoclose-after")).isEqualTo("90d");
  }

  private static String fromYml(ConfigurableEnvironment environment, String key) {
    return environment.getPropertySources().stream()
        .filter(source -> source.getName().contains("[application.yml]"))
        .map(source -> source.getProperty(key))
        .filter(Objects::nonNull)
        .map(String::valueOf)
        .findFirst()
        .orElse(null);
  }

  @Test
  void SSM의_솔라피_키로_실제_솔라피_구현이_만들어지고_가짜와_꺼짐은_없다() {
    assertThat(context.getBean(SmsGateway.class)).isInstanceOf(SolapiSmsGateway.class);
    assertThat(context.getBean(VerificationSmsSender.class))
        .isInstanceOf(SolapiVerificationSmsSender.class);
    assertThat(context.getBeanNamesForType(SolapiClient.class)).hasSize(1);
    assertThat(context.getBeanNamesForType(DisabledSmsGateway.class)).isEmpty();
    assertThat(context.getBeanNamesForType(FakeSmsGateway.class)).isEmpty();
  }

  @Test
  void 설정은_SSM_값과_yml_공식_주소이고_문자열로_보이지_않는다() {
    SolapiSettings settings = context.getBean(SolapiSettings.class);

    assertThat(settings.baseUrl()).isEqualTo(URI.create("https://api.solapi.com"));
    assertThat(settings.apiKey()).isEqualTo("test-key");
    assertThat(settings.sender()).isEqualTo("0212345678");
    assertThat(settings.toString())
        .doesNotContain("test-key")
        .doesNotContain("test-secret")
        .doesNotContain("0212345678");
  }
}
