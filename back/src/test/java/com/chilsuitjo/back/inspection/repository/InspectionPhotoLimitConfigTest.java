package com.chilsuitjo.back.inspection.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * 점검 하나 사진 한도 설정 위치(#866). {@link InspectionPhotos}는 {@code photo.max.inspection}(06 0-1)을 읽으므로 설정도
 * 그 이름이어야 값을 바꿨을 때 적용된다. 한도로 거절하는 동작은 사진 붙이기 테스트가 본다.
 */
class InspectionPhotoLimitConfigTest {

  @Test
  void 점검_사진_한도는_photo_max_아래에_있다() {
    Properties app = yaml("application.yml");

    assertThat(app.getProperty("photo.max.inspection")).isEqualTo("40");
    assertThat(app.getProperty("upload.daily.inspection")).isNull();
  }

  private static Properties yaml(String path) {
    YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
    factory.setResources(new ClassPathResource(path));
    return factory.getObject();
  }
}
