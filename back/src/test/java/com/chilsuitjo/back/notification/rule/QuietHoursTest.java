package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class QuietHoursTest {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private final QuietHours night = new QuietHours(LocalTime.of(21, 0), LocalTime.of(8, 0), SEOUL);

  private static Instant kst(String local) {
    return LocalDateTime.parse(local).atZone(SEOUL).toInstant();
  }

  @Test
  void 낮에는_미루지_않는다() {
    assertThat(night.holdUntil(kst("2026-03-02T08:00"))).isEmpty();
    assertThat(night.holdUntil(kst("2026-03-02T20:59:59"))).isEmpty();
  }

  @Test
  void 밤_21시부터는_다음_날_08시로_미룬다() {
    assertThat(night.holdUntil(kst("2026-03-02T21:00"))).contains(kst("2026-03-03T08:00"));
    assertThat(night.holdUntil(kst("2026-03-02T23:59:59"))).contains(kst("2026-03-03T08:00"));
  }

  @Test
  void 자정_뒤_08시_전에는_그날_08시로_미룬다() {
    assertThat(night.holdUntil(kst("2026-03-03T00:00"))).contains(kst("2026-03-03T08:00"));
    assertThat(night.holdUntil(kst("2026-03-03T07:59:59"))).contains(kst("2026-03-03T08:00"));
  }

  @Test
  void 시각은_UTC가_아니라_설정한_시간대로_본다() {
    // UTC 13:00 = 한국 22:00
    assertThat(night.holdUntil(Instant.parse("2026-03-02T13:00:00Z")))
        .contains(kst("2026-03-03T08:00"));
    // UTC 23:00 = 한국 다음 날 08:00
    assertThat(night.holdUntil(Instant.parse("2026-03-02T23:00:00Z"))).isEmpty();
  }

  @Test
  void 한도에_닿으면_다음_날_보류가_끝나는_시각이다() {
    assertThat(night.nextDayStart(kst("2026-03-02T09:30"))).isEqualTo(kst("2026-03-03T08:00"));
    assertThat(night.nextDayStart(kst("2026-03-02T20:59"))).isEqualTo(kst("2026-03-03T08:00"));
  }

  @Test
  void 밤을_넘지_않는_구간도_읽는다() {
    QuietHours noon = new QuietHours(LocalTime.of(12, 0), LocalTime.of(13, 0), SEOUL);
    assertThat(noon.holdUntil(kst("2026-03-02T11:59"))).isEmpty();
    assertThat(noon.holdUntil(kst("2026-03-02T12:30"))).contains(kst("2026-03-02T13:00"));
    assertThat(noon.holdUntil(kst("2026-03-02T13:00"))).isEmpty();
  }

  @Test
  void 시작과_끝이_같으면_만들지_않는다() {
    assertThatThrownBy(() -> new QuietHours(LocalTime.of(8, 0), LocalTime.of(8, 0), SEOUL))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
