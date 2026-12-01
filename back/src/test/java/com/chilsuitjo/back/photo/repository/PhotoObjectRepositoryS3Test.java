package com.chilsuitjo.back.photo.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.config.S3Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.ConversionService;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig({
  S3Config.class,
  PhotoObjectRepository.class,
  PhotoObjectRepositoryS3Test.Conversions.class
})
@TestPropertySource(
    properties = {
      "photo.s3.bucket=${PHOTO_S3_BUCKET}",
      "photo.s3.region=${PHOTO_S3_REGION:ap-northeast-2}"
    })
@EnabledIfEnvironmentVariable(named = "PHOTO_S3_BUCKET", matches = "\\S+")
class PhotoObjectRepositoryS3Test {

  @Autowired private PhotoObjectRepository repository;

  /**
   * 축소 문맥에는 Boot의 변환기가 없어 {@code S3Config}의 {@code Duration} 설정값(30s·10s·10m, #555)을 바꾸지 못하고 문맥이 뜨지
   * 않는다. 앱과 같은 변환기를 둔다.
   */
  @Configuration
  static class Conversions {
    @Bean
    static ConversionService conversionService() {
      return ApplicationConversionService.getSharedInstance();
    }
  }

  @Test
  void listsPendingKeys() {
    assertThat(repository.listPendingKeys())
        .hasSizeLessThanOrEqualTo(10)
        .allSatisfy(key -> assertThat(key).startsWith("pending/"));
  }
}
