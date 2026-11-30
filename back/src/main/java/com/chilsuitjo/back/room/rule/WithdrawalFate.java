package com.chilsuitjo.back.room.rule;

/**
 * 회원이 탈퇴하면 그 회원의 호실 기록 하나가 어떻게 되는지(03 6-4, 06 KEEP-4a·4b). 탈퇴 전 안내({@code GET
 * /api/me/withdraw-preview}, KEEP-4e)와 탈퇴 처리가 같은 범위의 호실을 이 기준으로 나눈다(room {@code WithdrawalRooms},
 * #461). 한 호실은 셋 중 하나에만 든다.
 */
public enum WithdrawalFate {
  /**
   * 혼자 쓴 기록: 바로 숨기고 5일 안에 통째 지운다(KEEP-4a). 상대 측 회원이 한 번도 연결되지 않은 호실과 합류 전 기록이다. 합류 전 기록은 쓴 사람이 탈퇴하면
   * 지우므로(03 2장 "같은 집 기록이 있을 때", 05 0장) 연결 시각과 상관없이 여기에 든다.
   */
  SOLO,

  /** 상대가 연결된 적 있지만 이미 탈퇴했다. 양쪽 다 탈퇴라 바로 숨기고 5일 안에 지운다(03 6-4 "양쪽 다 탈퇴"). */
  BOTH_WITHDRAWN,

  /** 공동 기록: 내 이름을 가리고 보관 기간까지 남는다(KEEP-4b). */
  SHARED;

  /**
   * 호실 하나의 운명.
   *
   * @param joinedAway 합류 전 기록인지({@code room_record.joined_into_id}가 있음)
   * @param counterpartEverConnected 상대 측 회원이 연결된 적 있는지({@code
   *     room_record.counterpart_first_connected_at}이 있음)
   * @param counterpartStatus 지금 상대 자리 상태
   */
  public static WithdrawalFate of(
      boolean joinedAway, boolean counterpartEverConnected, PartyStatus counterpartStatus) {
    if (joinedAway || !counterpartEverConnected) {
      return SOLO;
    }
    return counterpartStatus == PartyStatus.WITHDRAWN ? BOTH_WITHDRAWN : SHARED;
  }
}
