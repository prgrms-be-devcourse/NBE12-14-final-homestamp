package com.chilsuitjo.back.link.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 링크 열람자(로그인하지 않은 사람)는 기록의 내용과 상태를 바꿀 수 없다. 예외는 열람한 사실이 남는 것(LINK_VIEW)과 문자 그만 받기(OPT_OUT)뿐이다(03 5장
 * 불변식 5). 로그인 없이 부를 수 있는 링크 주소는 {@code SecurityConfig}의 {@code /api/public/**}라, 앱에 실제로 등록된 그 아래
 * 주소가 이 두 길뿐인지 본다. 새 공개 주소를 만들면 여기서 멈추고, 그 주소가 기록을 바꾸지 않는지 먼저 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("invariant-05")
class PublicLinkEndpointsTest {

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  @Test
  void 로그인_없이_부르는_링크_주소는_열람과_문자_그만_받기뿐이다() {
    Set<String> open = new TreeSet<>();
    for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
      for (String path : info.getPatternValues()) {
        if (path.startsWith("/api/public/")) {
          info.getMethodsCondition().getMethods().forEach(method -> open.add(method + " " + path));
          if (info.getMethodsCondition().getMethods().isEmpty()) {
            open.add("ANY " + path);
          }
        }
      }
    }

    assertThat(open).containsExactly("POST /api/public/links/stop", "POST /api/public/links/view");
  }
}
