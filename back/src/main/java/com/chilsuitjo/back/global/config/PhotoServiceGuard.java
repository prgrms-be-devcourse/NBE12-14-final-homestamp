package com.chilsuitjo.back.global.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 사진 창구 선택({@code photo.service}) 기동 검사. 빈을 만들기 전에 본다.
 *
 * <ul>
 *   <li>{@code prod}는 실제 구현({@code jpa}, {@code JpaPhotoService})만 받는다. 값이 없으면 {@code
 *       FakePhotoService}가 조용히 떠서(메모리 사진, 앱을 다시 띄우면 사라짐) 사용자가 붙인 증빙이 남지 않는다. 사진 버킷({@code
 *       photo.s3.bucket})도 비면 안 된다
 *   <li>모든 프로필에서 {@code fake}·{@code jpa}가 아닌 값(대소문자 다름 포함)은 받지 않는다. 그냥 두면 사진 창구 빈이 없다는 다른 오류로 멈춰
 *       원인이 가려진다
 *   <li>local·test는 값이 없으면 지금처럼 가짜다
 * </ul>
 *
 * <p>설정 값만 본다. S3에 실제로 닿는지(권한·버킷 존재)는 기동 때 부르지 않고 배포 뒤 점검과 사진 붙이기·삭제 지표로 본다.
 */
@Configuration(proxyBeanMethods = false)
public class PhotoServiceGuard {

  static final String SERVICE = "photo.service";

  @Bean
  static BeanFactoryPostProcessor photoServiceCheck(Environment environment) {
    return beanFactory -> check(environment);
  }

  /** 통과하지 못하면 {@link IllegalStateException}. */
  static void check(Environment environment) {
    String service = environment.getProperty(SERVICE);
    boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
    if (service != null && !service.equals("fake") && !service.equals("jpa")) {
      throw new IllegalStateException(
          "사진 창구(" + SERVICE + ")는 fake·jpa 중 하나다. 받지 않는 값이라 시작하지 않는다: " + service);
    }
    if (!prod) {
      return;
    }
    if (!"jpa".equals(service)) {
      throw new IllegalStateException(
          "prod에서는 실제 사진 창구("
              + SERVICE
              + "=jpa)로만 시작한다. 지금 값: "
              + (service == null ? "없음" : service));
    }
    if (environment.getProperty(ConditionalOnPhotoBucket.BUCKET, "").isBlank()) {
      throw new IllegalStateException(
          "prod에는 사진 버킷이 있어야 한다. " + ConditionalOnPhotoBucket.BUCKET + "를 넣어야 시작한다");
    }
  }
}
