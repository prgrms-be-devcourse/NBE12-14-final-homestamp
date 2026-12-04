package com.chilsuitjo.back.room;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/** 시험의 지금 판이 실제 설정(main application.yml)과 같은지 본다. 다르면 시험이 옛 판으로 통과하게 된다. */
class ShareConsentTestVersionTest {

  @Test
  void 시험의_지금_판은_설정의_공유_동의_판과_같다() {
    YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yml"));
    assertThat(yaml.getObject().getProperty("terms.version.share-consent"))
        .isEqualTo(ShareConsentTestVersion.CURRENT)
        .isNotEqualTo(ShareConsentTestVersion.PREVIOUS);
  }
}
