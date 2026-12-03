package com.chilsuitjo.back.global.config.ssm;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class SsmProdSettingsGuardPathTest {

  private final SsmProdSettingsGuard guard = new SsmProdSettingsGuard();

  @Test
  void 경로_설정이_없고_운영_경로를_읽었으면_통과한다() {
    StandardEnvironment environment = prodWith(SsmAppPath.PROD);

    assertDoesNotThrow(() -> guard.postProcessEnvironment(environment, null));
  }

  @Test
  void 성능_경로를_읽었고_설정도_성능이면_통과한다() {
    StandardEnvironment environment = prodWith(SsmAppPath.PERF);
    environment
        .getPropertySources()
        .addFirst(new MapPropertySource("env", Map.of(SsmAppPath.PROPERTY, SsmAppPath.PERF)));

    assertDoesNotThrow(() -> guard.postProcessEnvironment(environment, null));
  }

  @Test
  void 성능_경로를_읽었는데_나중에_실린_설정이_운영이면_시작을_막는다() {
    StandardEnvironment environment = prodWith(SsmAppPath.PERF);
    environment
        .getPropertySources()
        .addFirst(new MapPropertySource("late", Map.of(SsmAppPath.PROPERTY, SsmAppPath.PROD)));

    SsmConfigException error =
        assertThrows(
            SsmConfigException.class, () -> guard.postProcessEnvironment(environment, null));
    assertEquals("SSM 앱 경로가 import 때 읽은 경로와 다르다: app.ssm.app-path", error.getMessage());
  }

  @Test
  void 운영_경로를_읽었는데_나중에_실린_설정이_성능이면_시작을_막는다() {
    StandardEnvironment environment = prodWith(SsmAppPath.PROD);
    environment
        .getPropertySources()
        .addFirst(new MapPropertySource("late", Map.of(SsmAppPath.PROPERTY, SsmAppPath.PERF)));

    assertThrows(SsmConfigException.class, () -> guard.postProcessEnvironment(environment, null));
  }

  private static StandardEnvironment prodWith(String readPath) {
    StandardEnvironment environment = new StandardEnvironment();
    environment.setActiveProfiles("prod");
    environment
        .getPropertySources()
        .addLast(
            new RedactedSsmPropertySource(readPath, Map.of("app.origin", "https://x.example")));
    return environment;
  }
}
