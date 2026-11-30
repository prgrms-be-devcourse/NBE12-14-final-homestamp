package com.chilsuitjo.back.link.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;

/**
 * 문자 그만 받기({@code OPT_OUT})의 상태 전이. 링크에 바꿀 상태 칸이 없다. 자리 번호 비우기 결과({@code LinkStopStateStore#load})를
 * 그대로 넘긴다.
 */
public final class LinkStopTransitions implements Transitions<InvitePhoneClearResult> {

  public static final LinkStopTransitions INSTANCE = new LinkStopTransitions();

  private LinkStopTransitions() {}

  @Override
  public InvitePhoneClearResult initial() {
    return InvitePhoneClearResult.UNCHANGED;
  }

  @Override
  public InvitePhoneClearResult apply(InvitePhoneClearResult now, ActionEntry action) {
    return now;
  }
}
