package com.chilsuitjo.back.notification.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;

/**
 * 다시 보내기의 전이(06 NOTI-6b, 03 K "최종 실패 → 발송 요청됨 (한 번)"). 읽은 상태에 막는 이유가 있으면 거절하고, 없으면 다시 보냄이다. 저장(새
 * 통지와 문자 줄)은 {@code NoticeResendStateStore.save}가 한다.
 */
public enum NoticeResendTransitions implements Transitions<NoticeResendState> {
  INSTANCE;

  @Override
  public NoticeResendState initial() {
    return NoticeResendState.of(NoticeResendState.Block.NONE);
  }

  @Override
  public NoticeResendState apply(NoticeResendState now, ActionEntry action) {
    if (action.type() != ActionType.RESEND_NOTICE) {
      throw new IllegalArgumentException("다시 보내기 전이가 아닌 행동이에요: " + action.type());
    }
    return switch (now.blocked()) {
      case USED -> throw new BusinessException(ErrorCode.RESEND_USED);
      case NOT_NOW -> throw new BusinessException(ErrorCode.INVALID_STATE);
      case NONE -> new NoticeResendState(NoticeResendState.Block.NONE, true);
    };
  }
}
