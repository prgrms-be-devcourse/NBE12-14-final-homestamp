package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class S3DeleteWorkerGuardTest {

  private static MockEnvironment env(String profile, String bucket, String enabled) {
    MockEnvironment environment = new MockEnvironment();
    if (profile != null) {
      environment.setActiveProfiles(profile);
    }
    if (bucket != null) {
      environment.setProperty("photo.s3.bucket", bucket);
    }
    if (enabled != null) {
      environment.setProperty("app.photo-erase.worker.enabled", enabled);
    }
    return environment;
  }

  @Test
  void prod에서_작업자가_꺼져_있거나_값이_없거나_잘못되면_시작하지_않는다() {
    for (String enabled : new String[] {"false", null, "", "TRUE", "yes"}) {
      assertThatThrownBy(() -> S3DeleteWorkerGuard.check(env("prod", "homestamp-photos", enabled)))
          .as(String.valueOf(enabled))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("app.photo-erase.worker.enabled=true");
    }
  }

  @Test
  void prod에서_작업자를_켜면_시작한다() {
    assertThatCode(() -> S3DeleteWorkerGuard.check(env("prod", "homestamp-photos", "true")))
        .doesNotThrowAnyException();
  }

  @Test
  void local_test는_버킷이_있어도_작업자가_꺼진_채_시작한다() {
    for (String profile : new String[] {"local", "test", null}) {
      assertThatCode(() -> S3DeleteWorkerGuard.check(env(profile, "homestamp-photos", "false")))
          .as(String.valueOf(profile))
          .doesNotThrowAnyException();
    }
    assertThatCode(() -> S3DeleteWorkerGuard.check(env("test", null, null)))
        .doesNotThrowAnyException();
  }
}
