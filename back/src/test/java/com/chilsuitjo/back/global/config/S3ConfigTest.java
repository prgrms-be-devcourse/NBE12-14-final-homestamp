package com.chilsuitjo.back.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;

class S3ConfigTest {

  @Test
  void 호출과_시도에_시간_제한을_둔다() {
    ClientOverrideConfiguration c =
        S3Config.timeouts(Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofMinutes(10));

    assertThat(c.apiCallTimeout()).contains(Duration.ofSeconds(30));
    assertThat(c.apiCallAttemptTimeout()).contains(Duration.ofSeconds(10));
  }

  @Test
  void 호출_하나가_다시_가져가기_기준의_절반보다_길면_시작하지_않는다() {
    assertThatThrownBy(() ->
            S3Config.timeouts(
                Duration.ofMinutes(5), Duration.ofSeconds(10), Duration.ofMinutes(10)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("stale-after");
  }

  @Test
  void 시도_하나가_호출보다_길거나_0이면_시작하지_않는다() {
    assertThatThrownBy(() ->
            S3Config.timeouts(
                Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(10)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> S3Config.timeouts(Duration.ofSeconds(10), Duration.ZERO, Duration.ofMinutes(10)))
        .isInstanceOf(IllegalStateException.class);
  }
}
