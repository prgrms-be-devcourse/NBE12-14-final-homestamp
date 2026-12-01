package com.chilsuitjo.back.notification.service;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 배포 전 설정 검사(OPS-2 켜기 조건, #699): {@code prod}에서 고아 사진 확인 작업자({@code
 * app.orphan-check.worker.enabled})를 켰는데 사진 저장소 구현({@link OrphanPhotoFiles}, C #715, 사진 버킷이 있을 때만
 * 생김)이 없으면 시작하지 않는다. 그대로 뜨면 작업자가 줄을 꺼내지 않고 warn 로그만 남겨, 켰다고 믿는 동안 카드 없는 사진이 지워지지 않는다. 시작하지 않으면
 * 블루/그린 배포의 상태 확인을 통과하지 못해 새 판이 트래픽을 받지 않는다.
 *
 * <p>꺼 두는 것은 막지 않는다(켜기는 D가 정함, #699 ③). local·test는 막지 않고 작업자의 warn 로그만 남긴다. 구현이 있는지는 빈 정의로 본다(빈을
 * 만들지 않음): 조건({@code @ConditionalOnPhotoBucket})은 설정 클래스를 읽을 때 이미 가려졌다.
 */
@Configuration(proxyBeanMethods = false)
public class OrphanCheckWorkerGuard {

  static final String ENABLED = "app.orphan-check.worker.enabled";

  @Bean
  static BeanFactoryPostProcessor orphanCheckWorkerCheck(Environment environment) {
    return beanFactory ->
        check(
            environment,
            beanFactory.getBeanNamesForType(OrphanPhotoFiles.class, true, false).length > 0);
  }

  /**
   * 작업자({@link OrphanCheckPoller})가 뜨는 값과 같게 본다: {@code @ConditionalOnProperty(havingValue =
   * "true")}는 대소문자를 가리지 않는다. {@code "true".equals}로 보면 {@code TRUE}로 켠 판이 작업자는 뜨고 이 검사는 지나간다.
   */
  static boolean enabled(Environment environment) {
    String value = environment.getProperty(ENABLED);
    return value != null && value.trim().equalsIgnoreCase("true");
  }

  /** 통과하지 못하면 {@link IllegalStateException}. */
  static void check(Environment environment, boolean storePresent) {
    boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
    if (prod && enabled(environment) && !storePresent) {
      throw new IllegalStateException(
          "prod에서 고아 사진 확인 작업자("
              + ENABLED
              + "=true)를 켰지만 사진 저장소 구현(OrphanPhotoFiles)이 없어 시작하지 않는다: 사진 버킷 설정과 photo 구현을 확인(#699)");
    }
  }
}
