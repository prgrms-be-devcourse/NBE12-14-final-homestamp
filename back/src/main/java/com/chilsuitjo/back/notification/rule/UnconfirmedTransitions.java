package com.chilsuitjo.back.notification.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.Transitions;

/**
 * 미확인 처리 행동({@code MARK_UNCONFIRMED})의 전이. 잠근 뒤 정한 처리를 그대로 넘긴다. 할 수 있는지는 {@code
 * UnconfirmedStateStore.check}가 잠근 뒤 본다(서버 행동이라 사용자 규칙 오류가 없다).
 */
public enum UnconfirmedTransitions implements Transitions<UnconfirmedPlan> {
  INSTANCE;

  @Override
  public UnconfirmedPlan initial() {
    return null;
  }

  @Override
  public UnconfirmedPlan apply(UnconfirmedPlan now, ActionEntry action) {
    return now;
  }
}
