package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UnconfirmedKeyTest {

  @Test
  void 키는_요청과_미확인_기한마다_다르고_행동_키_한도_안이다() {
    UUID request = UUID.randomUUID();
    Instant due = Instant.parse("2026-11-29T00:00:00.123456Z");

    String key = UnconfirmedKey.of(request, due);

    assertThat(key).startsWith("uc:").hasSize(37);
    assertThat(UnconfirmedKey.of(request, due)).isEqualTo(key);
    assertThat(UnconfirmedKey.of(request, due.plusNanos(1_000))).isNotEqualTo(key);
    assertThat(UnconfirmedKey.of(UUID.randomUUID(), due)).isNotEqualTo(key);
  }
}
