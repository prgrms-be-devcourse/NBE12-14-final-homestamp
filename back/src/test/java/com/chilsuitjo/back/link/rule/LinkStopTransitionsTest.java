package com.chilsuitjo.back.link.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 문자 그만 받기 전이는 바꿀 상태가 없어 자리 번호 비우기 결과를 그대로 넘긴다. */
class LinkStopTransitionsTest {

  @Test
  void 처음_상태는_바꾼_것_없음이다() {
    assertThat(LinkStopTransitions.INSTANCE.initial()).isEqualTo(InvitePhoneClearResult.UNCHANGED);
  }

  @ParameterizedTest
  @EnumSource(InvitePhoneClearResult.class)
  void 결과를_그대로_넘긴다(InvitePhoneClearResult result) {
    assertThat(LinkStopTransitions.INSTANCE.apply(result, null)).isEqualTo(result);
  }
}
