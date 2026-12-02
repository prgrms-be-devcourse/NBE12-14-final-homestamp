package com.chilsuitjo.back.settlement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.settlement.service.AutocloseWorker.NoticeStage;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 자동 마감 예고 차례의 경계(03 A "마감 30일·7일 전 알림", 06 KEEP-2b, #537). */
class AutocloseNoticeStageTest {

  private static final Instant DUE = Instant.parse("2027-03-01T00:00:00Z");

  @Test
  void 삼십일_전_바로_앞은_차례가_없고_삼십일_전부터_30일_차례다() {
    assertThat(NoticeStage.at(DUE, DUE.minus(Duration.ofDays(30)).minusNanos(1000))).isEmpty();
    assertThat(NoticeStage.at(DUE, DUE.minus(Duration.ofDays(30)))).contains(NoticeStage.DAYS_30);
  }

  @Test
  void 칠일_전_바로_앞까지는_30일_차례이고_칠일_전부터_7일_차례다() {
    assertThat(NoticeStage.at(DUE, DUE.minus(Duration.ofDays(7)).minusNanos(1000)))
        .contains(NoticeStage.DAYS_30);
    assertThat(NoticeStage.at(DUE, DUE.minus(Duration.ofDays(7)))).contains(NoticeStage.DAYS_7);
  }

  @Test
  void 기한_바로_앞까지_7일_차례이고_기한부터는_예고가_아니라_마감이다() {
    assertThat(NoticeStage.at(DUE, DUE.minusNanos(1000))).contains(NoticeStage.DAYS_7);
    assertThat(NoticeStage.at(DUE, DUE)).isEmpty();
    assertThat(NoticeStage.at(DUE, DUE.plusSeconds(1))).isEmpty();
  }

  @Test
  void 한_번만_키는_호실과_차례로_정해지고_group_key_길이_안이다() {
    UUID room = UUID.fromString("0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b");
    assertThat(NoticeStage.DAYS_30.onceKey(room)).isEqualTo("AUTOCLOSE_SOON:" + room + ":30");
    assertThat(NoticeStage.DAYS_7.onceKey(room)).isEqualTo("AUTOCLOSE_SOON:" + room + ":7");
    assertThat(NoticeStage.DAYS_30.onceKey(room).length()).isLessThanOrEqualTo(120);
  }

  @Test
  void 알림_만료가_가장_긴_차례_창보다_짧으면_작업자를_켤_수_없다() {
    assertThatThrownBy(() -> AutocloseScheduler.requireNoticeTtl(Duration.ofDays(22)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("23일");
    AutocloseScheduler.requireNoticeTtl(Duration.ofDays(23));
    AutocloseScheduler.requireNoticeTtl(Duration.ofDays(30));
  }
}
