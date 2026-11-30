package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessResourceFailureException;

/** 인증 정리 예약 연결(#587·#650). 정리 조건 자체는 각 정리 테스트가 본다. */
class AuthCleanupPollerTest {

  @Test
  void 두_정리를_모두_부르고_한쪽이_실패해도_다른_쪽은_돈다() {
    PhoneVerificationCleanup verifications = mock(PhoneVerificationCleanup.class);
    RefreshTokenCleanup refreshTokens = mock(RefreshTokenCleanup.class);
    doThrow(new DataAccessResourceFailureException("db down")).when(verifications).purge();
    when(refreshTokens.purgeExpired()).thenReturn(3);

    new AuthCleanupPoller(verifications, refreshTokens).purge();

    verify(verifications).purge();
    verify(refreshTokens).purgeExpired();
  }

  @Test
  void 앱은_켜고_테스트는_끈다() throws IOException {
    assertThat(yaml("application.yml").getProperty("app.auth.cleanup.enabled")).isEqualTo("true");
    assertThat(yaml("config/application.yml").getProperty("app.auth.cleanup.enabled"))
        .isEqualTo("false");
  }

  private static Properties yaml(String path) {
    YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
    factory.setResources(new ClassPathResource(path));
    return factory.getObject();
  }
}
