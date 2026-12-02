package com.chilsuitjo.back.global.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** 예약 작업은 값이 없으면 켜지고, 앱 문맥을 띄우는 운영 명령만 {@code app.scheduling.enabled=false}로 끈다(#691). */
class SchedulingConfigTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(SchedulingConfig.class);

  @Test
  void 값이_없으면_예약_작업을_켠다() {
    runner.run(context -> assertThat(context).hasSingleBean(SchedulingConfig.class));
  }

  @Test
  void 운영_명령은_예약_작업을_끈다() {
    runner
        .withPropertyValues("app.scheduling.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(SchedulingConfig.class));
  }
}
