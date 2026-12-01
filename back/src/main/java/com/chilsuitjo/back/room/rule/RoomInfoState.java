package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.global.common.PartySide;

/**
 * {@link RoomInfoTransitions}가 다루는 호실 정보(03 A "호실 정보 고치기", 06 ROOM-1c·1d). 요청할 때 호실을 잠근 뒤 읽는 값이다.
 *
 * @param status 호실 상태
 * @param actorSide 행동하는 측
 * @param createdBySide 호실을 만든 측(지금 내 쪽)
 * @param counterpartStatus 반대쪽 자리 상태. 비어 있음·번호만이면 아직 처음 알리거나 초대하지 않았다(첫 문자는 초대, 03 B)
 * @param regionCode 지금 법정동 코드
 * @param alias 지금 별칭
 */
public record RoomInfoState(
    RoomStatus status,
    PartySide actorSide,
    PartySide createdBySide,
    PartyStatus counterpartStatus,
    String regionCode,
    String alias) {

  RoomInfoState withInfo(PartySide newSide, String newRegionCode, String newAlias) {
    return new RoomInfoState(
        status, actorSide, newSide, counterpartStatus, newRegionCode, newAlias);
  }
}
