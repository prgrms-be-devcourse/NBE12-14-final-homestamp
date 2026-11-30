package com.chilsuitjo.back.global.security;

import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * prod 프로필 테스트에서 로그인한 회원으로 요청한다. prod는 가짜 SSM({@code SsmTestParameterSource.validParameters})의 로그인
 * 토큰 키로 서명하므로 {@link SecurityTestSupport}(local·test 키)로는 401이다.
 */
public final class ProdLoginTestSupport {

  /** {@code SsmTestParameterSource.validParameters()}의 {@code app.keys.access-token}과 같아야 한다. */
  private static final String PROD_TEST_ACCESS_KEY =
      "access-token-secret-which-is-long-enough-0001";

  private static final JwtEncoder ENCODER =
      AccessTokens.encoder(AccessTokens.secretKey(PROD_TEST_ACCESS_KEY));

  private ProdLoginTestSupport() {}

  public static RequestPostProcessor prodLoginAs(UUID memberId) {
    String token =
        AccessTokens.encode(
            ENCODER,
            memberId,
            UUID.randomUUID(),
            Instant.EPOCH,
            Instant.parse("2100-01-01T00:00:00Z"));
    return request -> {
      request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
      return request;
    };
  }
}
