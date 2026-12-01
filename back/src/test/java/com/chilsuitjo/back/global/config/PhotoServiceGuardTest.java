package com.chilsuitjo.back.global.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PhotoServiceGuardTest {

  private static MockEnvironment env(String profile, String service, String bucket) {
    MockEnvironment environment = new MockEnvironment();
    if (profile != null) {
      environment.setActiveProfiles(profile);
    }
    if (service != null) {
      environment.setProperty("photo.service", service);
    }
    if (bucket != null) {
      environment.setProperty("photo.s3.bucket", bucket);
    }
    return environment;
  }

  @Test
  void prod는_jpa와_버킷이_있으면_시작한다() {
    assertThatCode(() -> PhotoServiceGuard.check(env("prod", "jpa", "homestamp-photos")))
        .doesNotThrowAnyException();
  }

  @Test
  void prod에서_가짜이거나_값이_없거나_비었으면_시작하지_않는다() {
    for (String service : new String[] {"fake", null}) {
      assertThatThrownBy(() -> PhotoServiceGuard.check(env("prod", service, "homestamp-photos")))
          .as(String.valueOf(service))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("photo.service=jpa");
    }
  }

  @Test
  void 모르는_값이나_대문자는_어느_프로필에서도_시작하지_않는다() {
    for (String profile : new String[] {"prod", "local", "test"}) {
      for (String service : new String[] {"JPA", "s3", "", " jpa"}) {
        assertThatThrownBy(() -> PhotoServiceGuard.check(env(profile, service, "homestamp-photos")))
            .as(profile + "/" + service)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fake·jpa 중 하나다");
      }
    }
  }

  @Test
  void prod에서_버킷이_없거나_비었으면_시작하지_않는다() {
    for (String bucket : new String[] {null, "", "  "}) {
      assertThatThrownBy(() -> PhotoServiceGuard.check(env("prod", "jpa", bucket)))
          .as(String.valueOf(bucket))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("photo.s3.bucket");
    }
  }

  @Test
  void local_test는_값이_없으면_가짜_그대로_시작한다() {
    for (String profile : new String[] {"local", "test"}) {
      assertThatCode(() -> PhotoServiceGuard.check(env(profile, null, null)))
          .doesNotThrowAnyException();
      assertThatCode(() -> PhotoServiceGuard.check(env(profile, "fake", null)))
          .doesNotThrowAnyException();
      assertThatCode(() -> PhotoServiceGuard.check(env(profile, "jpa", "b")))
          .doesNotThrowAnyException();
    }
  }
}
