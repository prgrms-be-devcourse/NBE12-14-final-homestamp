package com.chilsuitjo.back.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OpenApiConfigTest {

  @Test
  void 컨트롤러_패키지에서_도메인_이름을_꺼낸다() {
    assertThat(OpenApiConfig.domainOf("com.chilsuitjo.back.room.controller")).isEqualTo("room");
    assertThat(OpenApiConfig.domainOf("com.chilsuitjo.back.timeline")).isEqualTo("timeline");
  }

  @Test
  void 우리_패키지가_아니면_빈_이름이라_기본_묶음으로_남는다() {
    assertThat(OpenApiConfig.domainOf("org.springdoc.webmvc.api")).isEmpty();
  }
}
