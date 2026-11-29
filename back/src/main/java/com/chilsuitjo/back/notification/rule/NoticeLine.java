package com.chilsuitjo.back.notification.rule;

import com.chilsuitjo.back.notification.dto.NoticeStep;
import java.util.List;

/**
 * 보낸 측이 보는 통지 상태 한 줄(03 K "보낸 사람에게", 06 NOTI-4a). 화면 문구는 화면이 정하고 여기는 어느 줄인지만 정한다. "발송 성공"이라는 줄은
 * 없다(받았다는 오해).
 *
 * <p>발송 요청됨은 둘로 나뉜다: 밤·한도로 미뤘으면 {@link #DEFERRED}("내일 아침에 보낼게요"), 아니면 {@link #SOON}. 미룬 이유와 시각은 말하지
 * 않는다(03 K). 어느 줄이든 남은 시간은 보이지 않는다: 기다림은 전달·열람 뒤에야 시작한다(06 NOTI-4b).
 */
public enum NoticeLine {
  /** 곧 보낼게요(발송 요청됨, 모으는 중 포함). */
  SOON,
  /** 내일 아침에 보낼게요(발송 요청됨인데 밤 보류·한도로 미룸, 06 NOTI-4b). */
  DEFERRED,
  /** 보냈어요 · 받았는지 확인 중. 남은 시간 없이 "받으면 그때부터 72시간을 세요". */
  SENT,
  /** 받았어요(이때부터 남은 시간). */
  DELIVERED,
  /** 열어 봤어요(링크 열람, 회원이면 알림 확인). */
  VIEWED,
  /** 문자가 가지 않았어요(최종 실패). */
  FAILED,
  /** 서비스 안 알림으로 알렸어요(문자가 없는 회원: 문자를 끔·수신 거부 등, 아직 열지 않음). 문자를 켠 회원은 문자 상태가 줄이다. */
  IN_APP;

  /**
   * 한 요청의 통지 이력(만든 순서)에서 지금 보일 줄. 보내기 전 취소({@code CANCELLED})는 일부러 멈춘 것이라 줄을 정하지 않고(03 K "보내기 전
   * 취소"), 남은 통지 중 마지막으로 만든 것이 줄이다: 재통지·다시 보내기는 앞 통지 뒤에 만들어지므로 그것이 "지금"이다. 그런 통지가 없으면 null.
   */
  public static NoticeLine of(List<NoticeStep> history) {
    NoticeStep last = lastShown(history);
    if (last == null) {
      return null;
    }
    return switch (last.status()) {
      case VIEWED -> VIEWED;
      case REQUESTED ->
          last.channel() == NoticeChannel.IN_APP ? IN_APP : last.deferred() ? DEFERRED : SOON;
      case SENT -> last.channel() == NoticeChannel.IN_APP ? IN_APP : SENT;
      case DELIVERED -> last.channel() == NoticeChannel.IN_APP ? IN_APP : DELIVERED;
      case FAILED -> FAILED;
      case CANCELLED -> throw new IllegalStateException("취소한 통지는 줄을 정하지 않아요");
    };
  }

  /** {@link #of}가 고른 통지가 재통지면 true. */
  public static boolean renotified(List<NoticeStep> history) {
    NoticeStep last = lastShown(history);
    return last != null && last.kind() == NoticeKind.RENOTIFY;
  }

  /**
   * 문자를 켠 회원에게는 같은 요청 통지가 문자와 서비스 안 알림 두 줄로 생긴다(NOTI-1, decisions 2026-11-29). 아직 열지 않은 서비스 안 알림
   * 통지는 같은 종류의 문자 통지(보내기 전 취소 제외)가 있으면 줄을 정하지 않는다(문자 상태가 더 많이 알려 줌). 같은 종류의 서비스 안 알림을 열었으면 그 종류의 줄은
   * 열어 봤어요다(문자가 아직 가지 않았거나 실패했어도 회원은 이미 봤다).
   */
  private static NoticeStep lastShown(List<NoticeStep> history) {
    NoticeStep last = null;
    for (NoticeStep step : history) {
      if (step.status() == NoticeStatus.CANCELLED || unopenedBesideSms(step, history)) {
        continue;
      }
      last = step;
    }
    if (last == null || last.status() == NoticeStatus.VIEWED) {
      return last;
    }
    for (NoticeStep step : history) {
      if (step.channel() == NoticeChannel.IN_APP
          && step.status() == NoticeStatus.VIEWED
          && step.kind() == last.kind()) {
        return step;
      }
    }
    return last;
  }

  private static boolean unopenedBesideSms(NoticeStep step, List<NoticeStep> history) {
    return step.channel() == NoticeChannel.IN_APP
        && step.status() != NoticeStatus.VIEWED
        && history.stream()
            .anyMatch(s ->
                s.channel() == NoticeChannel.SMS
                    && s.status() != NoticeStatus.CANCELLED
                    && s.kind() == step.kind());
  }
}
