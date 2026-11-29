package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * JVM 공유 테스트 DB({@link TestcontainersConfiguration})는 다른 컨텍스트가 닫혀도 꺼지지 않는다(#467 CI 접속 거부의 회귀 테스트).
 *
 * <p>컨텍스트 캐시가 가득 차 오래된 컨텍스트가 닫히는 것과 같은 일을, 같은 설정으로 띄운 작은 컨텍스트를 닫아 만든다. 컨테이너를 빈으로 두면 Boot의 {@code
 * TestcontainersLifecycleBeanPostProcessor}가 이때 컨테이너를 끄고, 이 테스트의 DB 접속이 거부된다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class SharedTestDatabaseTest {

  @Autowired JdbcTemplate jdbc;

  @Test
  void 같은_설정의_다른_컨텍스트가_닫혀도_공유_DB에_접속한다() {
    new SpringApplicationBuilder(TestcontainersConfiguration.class)
        .web(WebApplicationType.NONE)
        .run()
        .close();

    assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
  }
}
