package com.chilsuitjo.back.global.config;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.global.security.SecurityConfig;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * API 문서(Swagger UI)의 제목·로그인 토큰·묶음 이름. 문서는 local·test 프로필에서만 켜진다(04 "API 문서", {@code
 * springdoc.api-docs.enabled}). API 기준은 06 4장이고, 이 문서는 서버가 실제로 받는 모양을 보여 주기만 한다.
 *
 * <p>묶음은 컨트롤러가 든 도메인 패키지로 정한다. 도메인 코드에 {@code @Tag}를 달지 않아도 되고, 새 컨트롤러도 자기 패키지 묶음에 들어간다. 표에 없는 패키지는
 * springdoc 기본 이름(컨트롤러 이름)으로 남는다.
 */
@Configuration
@ConditionalOnProperty(name = "springdoc.api-docs.enabled", havingValue = "true")
public class OpenApiConfig {

  private static final String BEARER = "bearer";
  private static final String BASE_PACKAGE = "com.chilsuitjo.back.";

  // 패키지 → 묶음 이름·설명. 이 순서대로 Swagger UI에 나온다
  private static final Map<String, Tag> TAGS = new LinkedHashMap<>();

  static {
    // @LoginMember 회원 ID는 토큰에서 오므로 요청 값 칸에 보이지 않게 한다
    SpringDocUtils.getConfig().addAnnotationsToIgnore(LoginMember.class);

    tag("auth", "가입·로그인", "가입, 로그인, 토큰 갱신, 휴대폰 인증, 비밀번호, 탈퇴");
    tag("member", "내 정보", "내 정보, 약관 확인");
    tag("room", "호실", "호실 만들기·초대·부위·거주 종료·공유 그만두기");
    tag("inspection", "점검", "입주·퇴거 점검(INSP)");
    tag("repair", "수리", "하자 등록부터 수리 끝까지, 원인 설명·진행 상황(REP)");
    tag("correction", "고친 내용", "남긴 기록을 고치고 상대가 확인(03 G)");
    tag("proposal", "비용 제안", "수리 비용 부담 제안(MONEY)");
    tag("payment", "지불", "지불 기록과 확인(MONEY)");
    tag("settlement", "정산", "퇴거 정산(SET)");
    tag("photo", "사진", "업로드 표, 사진 보기·숨기기·지우기(PHO)");
    tag("respond", "홈·알림 목록", "홈 화면 묶음과 알림 목록");
    tag("timeline", "타임라인", "호실 행동 기록 보기");
    tag("download", "내려받기", "기록.json과 사진 내려받기(DL)");
    tag("notification", "알림·요청", "서비스 안 알림 읽음, 보낸 요청, 공지·재통지(NOTI)");
    tag("link", "링크", "로그인 없이 여는 확인 링크(LINK)");
  }

  private static void tag(String pkg, String name, String description) {
    TAGS.put(pkg, new Tag().name(name).description(description));
  }

  @Bean
  OpenAPI homestampOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("HomeStamp API")
                .version("v1")
                .description(
                    "임대인·세입자 집 기록 API. 기준 명세는 docs/rules/06-요구사항-명세.md 4장이다.\n\n"
                        + "로그인이 필요한 API는 오른쪽 위 Authorize에 로그인 응답의 accessToken을 넣는다"
                        + "(Bearer는 붙이지 않음)."))
        .components(
            new Components()
                .addSecuritySchemes(
                    BEARER,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER))
        .tags(List.copyOf(TAGS.values()));
  }

  @Bean
  OperationCustomizer domainTag() {
    return (operation, handler) -> {
      Tag tag = TAGS.get(domainOf(handler.getBeanType().getPackageName()));
      if (tag != null) {
        operation.setTags(List.of(tag.getName()));
      }
      return operation;
    };
  }

  // 문서 전체에 건 토큰 요구를 로그인 없이 여는 API(SecurityConfig permitAll과 같은 목록)에서만 뺀다
  @Bean
  OpenApiCustomizer publicApiWithoutToken() {
    return openApi -> {
      if (openApi.getPaths() == null) {
        return;
      }
      openApi
          .getPaths()
          .forEach((path, item) -> {
            if (item.getPost() != null && SecurityConfig.isPublicPost(path)) {
              item.getPost().setSecurity(List.of());
            }
          });
    };
  }

  // com.chilsuitjo.back.room.controller → room
  static String domainOf(String packageName) {
    if (!packageName.startsWith(BASE_PACKAGE)) {
      return "";
    }
    String rest = packageName.substring(BASE_PACKAGE.length());
    int dot = rest.indexOf('.');
    return dot < 0 ? rest : rest.substring(0, dot);
  }
}
