package com.chilsuitjo.back.notification.rule;

import java.util.Objects;

/**
 * 다시 보내기(06 NOTI-6b) 한 번의 상태. {@code NoticeResendStateStore.load}가 읽기만 해서 채우고, {@link
 * NoticeResendTransitions}가 다시 보낼 수 있는지 판단한다. 같은 키로 다시 온 요청(재생)도 이 값을 다시 읽으므로 읽기에서 거절하지 않는다.
 *
 * @param blocked 다시 보낼 수 없는 이유. 보낼 수 있으면 {@link Block#NONE}
 * @param resent 다시 보내기를 마쳤나(처음 실행의 판단 뒤 true)
 */
public record NoticeResendState(Block blocked, boolean resent) {

  public NoticeResendState {
    Objects.requireNonNull(blocked, "blocked");
  }

  /** 다시 보낼 수 없는 이유. */
  public enum Block {
    NONE,
    /**
     * 이미 다시 보냈거나, 다시 보낼 횟수를 다 썼다(묶음 전체 두 번, 두 번째는 첫 다시 보내기가 운영 원인으로 실패했을 때만, #588. 06 NOTI-6b
     * {@code RESEND_USED}).
     */
    USED,
    /** 최종 실패가 아니거나, 요청·받는 사람·링크가 지금 다시 보낼 상태가 아니다({@code INVALID_STATE}). */
    NOT_NOW
  }

  public static NoticeResendState of(Block blocked) {
    return new NoticeResendState(blocked, false);
  }
}
