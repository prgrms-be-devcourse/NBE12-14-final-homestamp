package com.chilsuitjo.back.notification.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 서비스 안 알림 통지의 열람({@link Notice#markInAppViewed}, 06 NOTI-3c). */
class NoticeInAppViewedTest {

  private static final Instant T = Instant.parse("2026-11-29T01:00:00Z");

  @Test
  void 열지_않은_서비스_안_알림_통지만_열람이_되고_전달_시각은_적지_않는다() {
    Notice notice = notice(NoticeChannel.IN_APP);

    assertThat(notice.markInAppViewed(T.plusSeconds(60))).isTrue();
    assertThat(notice.getStatus()).isEqualTo(NoticeStatus.VIEWED);
    assertThat(notice.getViewedAt()).isEqualTo(T.plusSeconds(60));
    assertThat(notice.getDeliveredAt()).isNull();

    assertThat(notice.markInAppViewed(T.plusSeconds(120))).isFalse(); // 이미 열람
    assertThat(notice.getViewedAt()).isEqualTo(T.plusSeconds(60));
  }

  @Test
  void 문자_통지는_알림_열람으로_바꾸지_않는다() {
    Notice notice = notice(NoticeChannel.SMS);

    assertThat(notice.markInAppViewed(T)).isFalse();
    assertThat(notice.getStatus()).isEqualTo(NoticeStatus.REQUESTED);
  }

  private static Notice notice(NoticeChannel channel) {
    return new Notice(
        UUID.randomUUID(),
        UUID.randomUUID(),
        null,
        UUID.randomUUID(),
        NoticeKind.REQUEST,
        channel,
        null,
        T);
  }
}
