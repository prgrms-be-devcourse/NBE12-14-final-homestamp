package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.rule.NoticeResendState.Block;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 다시 보내기 전이(06 NOTI-6b): 막는 이유를 오류 코드로 바꾸고, 없으면 다시 보냄이다. 저장은 API 테스트가 본다. */
class NoticeResendTransitionsTest {

  private final NoticeResendTransitions rules = NoticeResendTransitions.INSTANCE;

  @Test
  void 처음_상태는_막는_이유가_없고_아직_보내지_않았다() {
    assertThat(rules.initial()).isEqualTo(new NoticeResendState(Block.NONE, false));
  }

  @Test
  void 막는_이유가_없으면_다시_보냄이다() {
    assertThat(rules.apply(NoticeResendState.of(Block.NONE), entry(ActionType.RESEND_NOTICE)))
        .isEqualTo(new NoticeResendState(Block.NONE, true));
  }

  @Test
  void 이미_다시_보냈으면_RESEND_USED_지금_보낼_상태가_아니면_INVALID_STATE다() {
    assertThatThrownBy(
            () -> rules.apply(NoticeResendState.of(Block.USED), entry(ActionType.RESEND_NOTICE)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.RESEND_USED));
    assertThatThrownBy(
            () -> rules.apply(NoticeResendState.of(Block.NOT_NOW), entry(ActionType.RESEND_NOTICE)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
  }

  @Test
  void 다른_행동은_받지_않는다() {
    assertThatThrownBy(
            () -> rules.apply(NoticeResendState.of(Block.NONE), entry(ActionType.RENOTIFY)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static ActionEntry entry(ActionType type) {
    ActionEntry entry = Mockito.mock(ActionEntry.class);
    Mockito.when(entry.type()).thenReturn(type);
    return entry;
  }
}
