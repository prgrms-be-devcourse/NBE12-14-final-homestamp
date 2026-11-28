package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 탈퇴하면 호실이 어떻게 되는지(03 6-4, 06 KEEP-4a·4b, #461). 한 줄이 한 경우다. */
class WithdrawalFateTest {

  @ParameterizedTest(name = "합류 전={0}, 연결된 적={1}, 상대={2} → {3}")
  @CsvSource({
    // 상대가 연결된 적 없으면 혼자 쓴 기록(번호만·초대만·거절)
    "false, false, EMPTY,           SOLO",
    "false, false, NUMBER_ONLY,     SOLO",
    "false, false, INVITED,         SOLO",
    "false, false, REJECTED,        SOLO",
    // 합류 전 기록은 쓴 사람이 탈퇴하면 지우므로 연결 시각과 상관없이 혼자 쓴 기록
    "true,  false, EMPTY,           SOLO",
    "true,  true,  CONNECTED,       SOLO",
    "true,  true,  WITHDRAWN,       SOLO",
    // 연결된 적 있는 상대가 이미 탈퇴했으면 양쪽 다 탈퇴
    "false, true,  WITHDRAWN,       BOTH_WITHDRAWN",
    // 나머지는 공동 기록
    "false, true,  CONNECTED,       SHARED",
    "false, true,  SHARING_STOPPED, SHARED",
  })
  void 호실_하나는_한_칸에만_든다(
      boolean joinedAway, boolean everConnected, PartyStatus counterpart, WithdrawalFate expected) {
    assertThat(WithdrawalFate.of(joinedAway, everConnected, counterpart)).isEqualTo(expected);
  }
}
