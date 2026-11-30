package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.config.ConditionalOnPhotoBucket;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 배포 전 설정 검사(#618): {@code prod}에서 사진 버킷이 있는데 사진 파일 삭제 작업자({@code app.photo-erase.worker.enabled})가
 * 켜져 있지 않으면 시작하지 않는다. 사진 지우기(06 PHO-5)는 켜고 끄는 설정 없이 열려 있어, 작업자 없이 트래픽을 받으면 사용자가 지운 사진 파일이 S3에 남기
 * 때문이다. 시작하지 않으면 블루/그린 배포의 상태 확인을 통과하지 못해 새 판이 트래픽을 받지 않는다.
 *
 * <p>local·test는 막지 않는다(버킷이 있어도). 그때는 {@link S3DeleteWorkerOffWarning}의 error 로그와 지표만 남긴다. 실행 중
 * 장애(지우기 실패·오래 남은 줄)는 이 검사가 아니라 지표({@code homestamp.photo.erase.overdue}·{@code failed})와 런북 {@code
 * DB-보관-삭제.md}로 다룬다.
 */
@Configuration(proxyBeanMethods = false)
public class S3DeleteWorkerGuard {

  static final String ENABLED = "app.photo-erase.worker.enabled";

  @Bean
  static BeanFactoryPostProcessor photoEraseWorkerCheck(Environment environment) {
    return beanFactory -> check(environment);
  }

  /** 통과하지 못하면 {@link IllegalStateException}. */
  static void check(Environment environment) {
    boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
    boolean bucket = !environment.getProperty(ConditionalOnPhotoBucket.BUCKET, "").isBlank();
    if (prod && bucket && !"true".equals(environment.getProperty(ENABLED))) {
      throw new IllegalStateException(
          "prod에서 사진 파일 삭제 작업자(" + ENABLED + "=true)가 꺼져 있어 시작하지 않는다: 지운 사진 파일이 S3에 남음(#618)");
    }
  }
}
