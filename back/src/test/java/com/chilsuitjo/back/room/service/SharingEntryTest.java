package com.chilsuitjo.back.room.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.room.rule.PartyStatus;
import org.junit.jupiter.api.Test;

/** 입구 스위치 판단(#314 D 7333479951): 켜짐·꺼짐 × 자리 상태. 버튼과 API가 이 판단 하나를 쓴다. */
class SharingEntryTest {

  @Test
  void 켜져_있으면_둘_다_열린다() {
    for (PartyStatus status : PartyStatus.values()) {
      assertThat(SharingEntry.allows(true, ActionType.STOP_SHARING, status)).isTrue();
      assertThat(SharingEntry.allows(true, ActionType.RESUME_SHARING, status)).isTrue();
    }
  }

  @Test
  void 꺼져_있으면_그만두기는_닫히고_다시_공유는_그만둔_자리만_열린다() {
    for (PartyStatus status : PartyStatus.values()) {
      assertThat(SharingEntry.allows(false, ActionType.STOP_SHARING, status))
          .as(status.name())
          .isFalse();
      assertThat(SharingEntry.allows(false, ActionType.RESUME_SHARING, status))
          .as(status.name())
          .isEqualTo(status == PartyStatus.SHARING_STOPPED);
    }
    assertThat(SharingEntry.allows(false, ActionType.STOP_SHARING, null)).isFalse();
  }
}
