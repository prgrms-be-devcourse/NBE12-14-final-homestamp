package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.dto.NoticeStep;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 보낸 측 통지 상태 한 줄(03 K "보낸 사람에게", 06 NOTI-4a). */
class NoticeLineTest {

  private static final Instant T = Instant.parse("2026-11-27T01:00:00Z");

  @Test
  void 통지가_없으면_한_줄도_없다() {
    assertThat(NoticeLine.of(List.of())).isNull();
    assertThat(NoticeLine.renotified(List.of())).isFalse();
  }

  @Test
  void 문자는_상태대로_한_줄이고_발송_성공이라는_줄은_없다() {
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.REQUESTED)))).isEqualTo(NoticeLine.SOON);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.SENT)))).isEqualTo(NoticeLine.SENT);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.DELIVERED)))).isEqualTo(NoticeLine.DELIVERED);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.VIEWED)))).isEqualTo(NoticeLine.VIEWED);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.FAILED)))).isEqualTo(NoticeLine.FAILED);
  }

  @Test
  void 서비스_안_알림은_열기_전까지_알림으로_알렸어요이고_열면_열어_봤어요다() {
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.DELIVERED)))).isEqualTo(NoticeLine.IN_APP);
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.VIEWED)))).isEqualTo(NoticeLine.VIEWED);
  }

  @Test
  void 마지막으로_만든_통지가_지금이고_재통지면_표시한다() {
    List<NoticeStep> history =
        List.of(sms(NoticeStatus.DELIVERED), step(NoticeKind.RENOTIFY, NoticeStatus.SENT));

    assertThat(NoticeLine.of(history)).isEqualTo(NoticeLine.SENT);
    assertThat(NoticeLine.renotified(history)).isTrue();
  }

  @Test
  void 실패_뒤_다시_보낸_통지가_지금이다() {
    List<NoticeStep> history = List.of(sms(NoticeStatus.FAILED), sms(NoticeStatus.REQUESTED));

    assertThat(NoticeLine.of(history)).isEqualTo(NoticeLine.SOON);
    assertThat(NoticeLine.renotified(history)).isFalse();
  }

  @Test
  void 보내기_전_취소는_줄을_정하지_않는다() {
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.CANCELLED)))).isNull();
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.FAILED), sms(NoticeStatus.CANCELLED))))
        .isEqualTo(NoticeLine.FAILED);
  }

  @Test
  void 문자를_켠_회원은_서비스_안_알림을_열기_전까지_문자_상태가_줄이고_열면_열어_봤어요다() {
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.REQUESTED), sms(NoticeStatus.SENT))))
        .isEqualTo(NoticeLine.SENT);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.SENT), inApp(NoticeStatus.REQUESTED))))
        .isEqualTo(NoticeLine.SENT);
    // 문자가 아직 가지 않았거나 실패했어도 회원이 알림을 열었으면 열어 봤어요
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.VIEWED), sms(NoticeStatus.REQUESTED))))
        .isEqualTo(NoticeLine.VIEWED);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.FAILED), inApp(NoticeStatus.VIEWED))))
        .isEqualTo(NoticeLine.VIEWED);
  }

  @Test
  void 문자가_없으면_서비스_안_알림이_줄이고_취소된_문자는_가리지_않는다() {
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.REQUESTED)))).isEqualTo(NoticeLine.IN_APP);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.CANCELLED), inApp(NoticeStatus.REQUESTED))))
        .isEqualTo(NoticeLine.IN_APP);
    // 종류가 다른 문자(재통지)는 요청 알림을 가리지 않고, 뒤에 만든 것이 줄이다
    assertThat(
            NoticeLine.of(
                List.of(
                    step(NoticeKind.RENOTIFY, NoticeStatus.SENT), inApp(NoticeStatus.REQUESTED))))
        .isEqualTo(NoticeLine.IN_APP);
  }

  @Test
  void 요청_알림을_열었어도_뒤에_만든_재통지가_지금이다() {
    List<NoticeStep> history =
        List.of(
            inApp(NoticeStatus.VIEWED),
            sms(NoticeStatus.DELIVERED),
            step(NoticeKind.RENOTIFY, NoticeStatus.REQUESTED));
    assertThat(NoticeLine.of(history)).isEqualTo(NoticeLine.SOON);
    assertThat(NoticeLine.renotified(history)).isTrue();
  }

  @Test
  void 밤이나_한도로_미룬_문자는_내일_아침에_보낼게요이고_보낸_뒤에는_그_줄이_아니다() {
    assertThat(NoticeLine.of(List.of(deferredSms()))).isEqualTo(NoticeLine.LATER);
    assertThat(NoticeLine.of(List.of(sms(NoticeStatus.REQUESTED)))).isEqualTo(NoticeLine.SOON);
    // 미룬 문자 옆에 아직 열지 않은 서비스 안 알림이 있어도 줄은 문자 쪽이다
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.REQUESTED), deferredSms())))
        .isEqualTo(NoticeLine.LATER);
    // 회원이 알림을 열었으면 미뤘어도 열어 봤어요다
    assertThat(NoticeLine.of(List.of(inApp(NoticeStatus.VIEWED), deferredSms())))
        .isEqualTo(NoticeLine.VIEWED);
  }

  private static NoticeStep sms(NoticeStatus status) {
    return step(NoticeKind.REQUEST, status);
  }

  private static NoticeStep inApp(NoticeStatus status) {
    return new NoticeStep(
        UUID.randomUUID(),
        NoticeKind.REQUEST,
        NoticeChannel.IN_APP,
        status,
        T,
        null,
        T,
        null,
        null,
        null,
        null,
        false);
  }

  private static NoticeStep step(NoticeKind kind, NoticeStatus status) {
    return new NoticeStep(
        UUID.randomUUID(),
        kind,
        NoticeChannel.SMS,
        status,
        T,
        null,
        null,
        null,
        null,
        null,
        null,
        false);
  }

  private static NoticeStep deferredSms() {
    return new NoticeStep(
        UUID.randomUUID(),
        NoticeKind.REQUEST,
        NoticeChannel.SMS,
        NoticeStatus.REQUESTED,
        T,
        null,
        null,
        null,
        null,
        null,
        null,
        true);
  }
}
