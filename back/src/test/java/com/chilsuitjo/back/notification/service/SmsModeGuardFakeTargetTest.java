package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.notification.rule.SmsMode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** 가짜 업체 시험 표시({@code app.sms.solapi.fake-target})의 기동 검사. 표시가 없으면 이전과 같고, 있으면 브리지 안 가짜 주소만 받는다. */
class SmsModeGuardFakeTargetTest {

  private static MockEnvironment prod(String baseUrl) {
    MockEnvironment environment =
        new MockEnvironment()
            .withProperty("app.sms.mode", "solapi")
            .withProperty("app.sms.solapi.api-key", "test-key")
            .withProperty("app.sms.solapi.api-secret", "test-secret")
            .withProperty("app.sms.solapi.sender", "0200000000")
            .withProperty("app.sms.solapi.base-url", baseUrl)
            .withProperty("app.delivery.poller.enabled", "true")
            .withProperty("app.sms.solapi.recipients", "team-only")
            .withProperty(
                "app.sms.solapi.allowlist",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
    environment.setActiveProfiles("prod");
    return environment;
  }

  private static MockEnvironment fake(String baseUrl) {
    return prod(baseUrl).withProperty("app.sms.solapi.fake-target", "true");
  }

  @Test
  void 표시가_있으면_prod에서도_브리지_안_가짜_주소로_시작한다() {
    assertThat(SmsModeGuard.check(fake("http://172.17.0.1:18998"))).isEqualTo(SmsMode.SOLAPI);
  }

  @Test
  void 표시가_없으면_가짜_주소는_이전처럼_거절한다() {
    assertThatThrownBy(() -> SmsModeGuard.check(prod("http://172.17.0.1:18998")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("app.sms.solapi.base-url");
  }

  @Test
  void 표시가_있으면_공식_주소와_다른_주소는_모두_거절한다() {
    for (String url :
        new String[] {
          "https://api.solapi.com",
          "https://api-static.solapi.com",
          "http://api.solapi.com",
          "https://172.17.0.1:18998",
          "http://127.0.0.1:18998",
          "http://172.17.0.2:18998",
          "http://172.17.0.1",
          "http://172.17.0.1:80",
          "http://172.17.0.1:18999",
          "http://172.17.0.1:8081",
          "http://172.17.0.1:18998/",
          "http://172.17.0.1:18998/x",
          "http://172.17.0.1:18998?a=1",
          "http://u@172.17.0.1:18998",
          "http://172.17.0.1.example.com:18998",
          "not a url"
        }) {
      assertThatThrownBy(() -> SmsModeGuard.check(fake(url)))
          .as(url)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("app.sms.solapi.base-url");
    }
  }

  @Test
  void 표시는_true만_받는다() {
    for (String value : new String[] {"false", "TRUE", "yes", "1", " true"}) {
      MockEnvironment environment =
          prod("http://172.17.0.1:18998").withProperty("app.sms.solapi.fake-target", value);
      assertThatThrownBy(() -> SmsModeGuard.check(environment))
          .as(value)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("app.sms.solapi.fake-target");
    }
  }

  @Test
  void 표시가_있어도_결과_조회와_받는_범위_검사는_그대로다() {
    MockEnvironment pollerOff =
        fake("http://172.17.0.1:18998").withProperty("app.delivery.poller.enabled", "false");
    assertThatThrownBy(() -> SmsModeGuard.check(pollerOff))
        .hasMessageContaining("app.delivery.poller.enabled");
    MockEnvironment emptyAllowlist =
        fake("http://172.17.0.1:18998").withProperty("app.sms.solapi.allowlist", "");
    assertThatThrownBy(() -> SmsModeGuard.check(emptyAllowlist))
        .hasMessageContaining("app.sms.solapi.allowlist");
  }

  @Test
  void 받는_범위_all이어도_표시가_있으면_주소는_가짜_업체_하나뿐이다() {
    MockEnvironment all =
        fake("http://172.17.0.1:18998")
            .withProperty("app.sms.solapi.recipients", "all")
            .withProperty("app.sms.solapi.allowlist", "");
    assertThat(SmsModeGuard.check(all)).isEqualTo(SmsMode.SOLAPI);
    for (String url : new String[] {"https://api.solapi.com", "https://api-static.solapi.com"}) {
      MockEnvironment official =
          fake(url)
              .withProperty("app.sms.solapi.recipients", "all")
              .withProperty("app.sms.solapi.allowlist", "");
      assertThatThrownBy(() -> SmsModeGuard.check(official))
          .as(url)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("app.sms.solapi.base-url");
    }
  }

  @Test
  void 표시가_있어도_prod에서_앱_안_가짜_발송기는_막는다() {
    MockEnvironment environment =
        fake("http://172.17.0.1:18998").withProperty("app.sms.mode", "fake");
    assertThatThrownBy(() -> SmsModeGuard.check(environment))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("prod");
  }
}
