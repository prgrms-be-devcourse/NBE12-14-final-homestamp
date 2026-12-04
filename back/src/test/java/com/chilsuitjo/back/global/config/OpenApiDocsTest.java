package com.chilsuitjo.back.global.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** test 프로필의 실제 API 문서(/v3/api-docs)가 로그인 없이 여는 API와 로그인 회원 인자를 맞게 보여 준다. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpenApiDocsTest {

  @Autowired private MockMvc mvc;

  @Test
  void 로그인_없이_여는_API는_토큰_요구를_비운다() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/api/auth/login'].post.security").isEmpty())
        .andExpect(
            jsonPath("$.paths['/api/auth/phone-verifications/{id}/verify'].post.security")
                .isEmpty())
        .andExpect(jsonPath("$.paths['/api/public/links/view'].post.security").isEmpty());
  }

  @Test
  void 로그인이_필요한_API는_전체_토큰_요구를_따른다() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(jsonPath("$.security[0].bearer").exists())
        .andExpect(jsonPath("$.paths['/api/me'].get.security").doesNotExist());
  }

  @Test
  void LoginMember_인자는_요청_값으로_보이지_않는다() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/api/me'].get.parameters").doesNotExist())
        .andExpect(jsonPath("$.paths..parameters[?(@.name == 'memberId')]").isEmpty());
  }
}
