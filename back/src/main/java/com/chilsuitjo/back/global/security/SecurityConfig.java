package com.chilsuitjo.back.global.security;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 보안 뼈대. 세션 없이 {@code Authorization: Bearer} 토큰만 본다(06 4-0 인증, 04 4-1). 폼 로그인·HTTP Basic·CSRF는 쓰지
 * 않는다 (쿠키 대신 헤더라 CSRF와 무관하다. 쿠키를 쓰는 재발급은 그 컨트롤러가 Origin을 확인한다, 04 4-1).
 *
 * <p>로그인 없이 여는 것은 06 4장에서 "누가"가 회원이 아닌 API와 아래 운영 확인 주소뿐이다. 나머지는 모두 로그인이 필요하고, 없거나 틀린 토큰은 {@code
 * LOGIN_REQUIRED}(401)로 다른 오류와 같은 모양(06 4-10)으로 돌려준다.
 *
 * <p>웹 서버가 있을 때만 켠다. 웹 없이 앱 문맥을 띄우는 일회성 운영 명령({@code PhotoThirdPartyCommand})에는 받을 요청이 없다.
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {

  /** API 문서를 여는 프로필. {@code prod}가 함께 켜지면 열지 않는다. */
  static final String DEV_PROFILES = "(local | test) & !prod";

  /** 06 4-1 "누구나"·"쿠키"·"인증 표". */
  private static final String[] PUBLIC_POSTS = {
    "/api/auth/phone-verifications",
    "/api/auth/phone-verifications/*/verify",
    "/api/auth/signup",
    "/api/auth/login",
    "/api/auth/refresh",
    "/api/auth/find-id",
    "/api/auth/reset-password",
  };

  /** 06 4-4 가입 전 링크(모두 POST). 링크 토큰은 요청 본문으로 받아 링크 도메인이 확인한다. */
  private static final String PUBLIC_LINKS = "/api/public/**";

  private static final List<PathPattern> PUBLIC_POST_PATTERNS =
      Stream.concat(Arrays.stream(PUBLIC_POSTS), Stream.of(PUBLIC_LINKS))
          .map(PathPatternParser.defaultInstance::parse)
          .toList();

  /**
   * 로그인 없이 여는 POST 주소인지. 아래 {@code permitAll}과 같은 목록을 본다. API 문서가 이 API에서 토큰 요구를 뺄 때 쓴다({@code
   * OpenApiConfig}).
   */
  public static boolean isPublicPost(String path) {
    PathContainer container = PathContainer.parsePath(path);
    return PUBLIC_POST_PATTERNS.stream().anyMatch(p -> p.matches(container));
  }

  /** 배포 스크립트가 앱이 떴는지 확인한다(04 블루/그린 전환). */
  // /healthz: prod에서 관리 포트를 뗀 뒤 앱 포트에 남기는 배포 헬스 체크 주소(application.yml prod). nginx는 이 주소를 앱에 넘기지
  // 않는다
  private static final String[] HEALTH = {"/actuator/health", "/actuator/health/**", "/healthz"};

  /**
   * Prometheus가 지표를 가져가는 프로필. 로컬 모니터링(#488)과 운영(04 11장 "수집 경로", 모니터링 EC2가 앱 EC2 사설 IP의 관리 포트를
   * 수집)이다. 어느 쪽이든 관리 포트로 온 요청만 연다({@link #onManagementPort}).
   */
  static final String MONITORING_PROFILES = "monitoring | prod";

  /**
   * Prometheus 수집 주소. 관리 포트에서만 노출된다(application.yml monitoring·prod 프로필의 management.server.port).
   */
  private static final String PROMETHEUS = "/actuator/prometheus";

  /** 서버가 뜬 뒤 Spring Boot가 채우는 실제 관리 포트. 관리 포트를 따로 두지 않으면 없다. */
  private static final String LOCAL_MANAGEMENT_PORT = "local.management.port";

  /** springdoc 주소(04 API 문서). springdoc 자체도 local·test에서만 켜진다. */
  private static final String[] API_DOCS = {
    "/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**"
  };

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      ObjectProvider<AccessTokenVerifier> verifiers,
      Environment environment,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    AccessTokenVerifier verifier = verifiers.getIfAvailable();
    if (verifier == null && environment.acceptsProfiles(Profiles.of("prod"))) {
      throw new IllegalStateException(
          "prod에는 실제 토큰 검증기(AccessTokenVerifier)가 있어야 한다. "
              + ConditionalOnLoginTokenKeys.ACCESS_KEY
              + "·"
              + ConditionalOnLoginTokenKeys.REFRESH_KEY
              + "를 넣어야 켜진다");
    }
    boolean devProfile = environment.acceptsProfiles(Profiles.of(DEV_PROFILES));
    boolean monitoringProfile = environment.acceptsProfiles(Profiles.of(MONITORING_PROFILES));

    http.csrf(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(new BearerTokenFilter(verifier), AnonymousAuthenticationFilter.class)
        .exceptionHandling(e -> e.authenticationEntryPoint(loginRequired(exceptionResolver)))
        .authorizeHttpRequests(auth -> {
          auth.requestMatchers(HttpMethod.POST, PUBLIC_POSTS).permitAll();
          auth.requestMatchers(HttpMethod.POST, PUBLIC_LINKS).permitAll();
          auth.requestMatchers(HttpMethod.GET, HEALTH).permitAll();
          if (devProfile) {
            auth.requestMatchers(HttpMethod.GET, API_DOCS).permitAll();
          }
          if (monitoringProfile) {
            auth.requestMatchers(onManagementPort(environment)).permitAll();
          }
          auth.anyRequest().authenticated();
        });
    return http.build();
  }

  /**
   * 관리 포트로 온 {@code GET /actuator/prometheus}만. 앱 포트로 온 같은 주소는 열지 않는다(앱 포트에는 지표가 없지만, 관리 포트를 잘못 설정해
   * 같은 포트가 되어도 로그인 없이 지표가 나가지 않게). 포트는 요청마다 읽는다(서버가 뜬 뒤에 정해짐).
   */
  static RequestMatcher onManagementPort(Environment environment) {
    return request -> {
      Integer managementPort = environment.getProperty(LOCAL_MANAGEMENT_PORT, Integer.class);
      Integer serverPort = environment.getProperty("local.server.port", Integer.class);
      return managementPort != null
          && !managementPort.equals(serverPort)
          && request.getLocalPort() == managementPort
          && HttpMethod.GET.matches(request.getMethod())
          && PROMETHEUS.equals(request.getRequestURI());
    };
  }

  /** 401 본문도 {@code GlobalExceptionHandler}가 만들게 넘겨, 다른 오류와 모양이 같다. */
  private static AuthenticationEntryPoint loginRequired(HandlerExceptionResolver resolver) {
    return (request, response, e) ->
        resolver.resolveException(
            request, response, null, new BusinessException(ErrorCode.LOGIN_REQUIRED));
  }
}
