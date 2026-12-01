package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.stereotype.Component;

/** 고아 사진 확인 작업자의 배포 전 설정 검사(OPS-2 켜기 조건, #699). */
class OrphanCheckWorkerGuardTest {

  private static MockEnvironment env(String profile, String enabled) {
    MockEnvironment environment = new MockEnvironment();
    if (profile != null) {
      environment.setActiveProfiles(profile);
    }
    if (enabled != null) {
      environment.setProperty("app.orphan-check.worker.enabled", enabled);
    }
    return environment;
  }

  @Test
  void prod에서_켰는데_사진_저장소_구현이_없으면_시작하지_않는다() {
    // 작업자를 띄우는 조건(@ConditionalOnProperty)은 대소문자를 가리지 않으므로 그 값들도 켬으로 본다
    for (String enabled : new String[] {"true", "TRUE", "True", " true "}) {
      assertThatThrownBy(() -> OrphanCheckWorkerGuard.check(env("prod", enabled), false))
          .as(enabled)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("app.orphan-check.worker.enabled=true")
          .hasMessageContaining("OrphanPhotoFiles");
    }
  }

  @Test
  void prod에서_구현이_있으면_켜도_시작하고_꺼_두는_것은_구현이_없어도_막지_않는다() {
    assertThatCode(() -> OrphanCheckWorkerGuard.check(env("prod", "true"), true))
        .doesNotThrowAnyException();
    for (String enabled : new String[] {"false", null, ""}) {
      assertThatCode(() -> OrphanCheckWorkerGuard.check(env("prod", enabled), false))
          .as(String.valueOf(enabled))
          .doesNotThrowAnyException();
    }
  }

  @Test
  void local_test는_구현_없이_켜도_시작한다() {
    for (String profile : new String[] {"local", "test", null}) {
      assertThatCode(() -> OrphanCheckWorkerGuard.check(env(profile, "true"), false))
          .as(String.valueOf(profile))
          .doesNotThrowAnyException();
    }
  }

  // ---- 실제 시작 단계: 구현 빈이 조건(사진 버킷)으로 가려진 뒤에 본다 ----

  /** photo 구현처럼 사진 버킷이 있을 때만 생기는 구현. */
  @Component
  @ConditionalOnProperty(name = "photo.s3.bucket")
  static class BucketOnlyStore implements OrphanPhotoFiles {
    @Override
    public Swept sweep(OrphanCheckOutbox.DueCheck claimed) {
      return Swept.KEPT;
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import({OrphanCheckWorkerGuard.class, BucketOnlyStore.class})
  static class Wiring {}

  private static ApplicationContextRunner prodRunner() {
    return new ApplicationContextRunner()
        .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
        .withUserConfiguration(Wiring.class)
        .withPropertyValues("app.orphan-check.worker.enabled=true");
  }

  @Test
  void 시작할_때_버킷이_없어_구현이_빠지면_막고_있으면_통과한다() {
    prodRunner()
        .run(context ->
            assertThat(context)
                .hasFailed()
                .getFailure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OrphanPhotoFiles"));
    prodRunner()
        .withPropertyValues("photo.s3.bucket=homestamp-photos")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(List.of(context.getBeanNamesForType(OrphanPhotoFiles.class))).hasSize(1);
        });
  }
}
