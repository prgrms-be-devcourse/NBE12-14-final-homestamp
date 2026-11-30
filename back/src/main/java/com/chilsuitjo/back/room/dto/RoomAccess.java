package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.RoomStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * 이 회원이 이 호실에서 무엇인지. 다른 도메인과 주고받는 값이다.
 *
 * @param roomRecordId 호실 기록
 * @param memberId 행동의 주체
 * @param partyId 내 당사자 자리
 * @param side 내 측
 * @param myStatus 내 자리 상태. 공유를 그만둔 사람의 확인을 막을 때 쓴다(CONS-3b)
 * @param roomStatus 호실 상태
 * @param joinedIntoRoomId 합류 전 기록이면 합류한 호실 기록. 아니면 null
 * @param counterpartStatus 상대 자리 상태
 * @param counterpartCutoff 상대가 남긴 기록을 이 시각 뒤로 빼는 기준(불변식 18). 상대가 탈퇴했으면 탈퇴 기준 시각(탈퇴자 자신의 지금 공유 중단
 *     시각, {@code RoomParties.departedCutoff()}, decisions 2026-11-30 (라))이고, 아니면 두 측 중 이른 공유 중단
 *     시각이다. 없으면 null. 사진 보이는 범위({@code PhotoSight})가 쓴다
 */
public record RoomAccess(
    UUID roomRecordId,
    UUID memberId,
    UUID partyId,
    PartySide side,
    PartyStatus myStatus,
    RoomStatus roomStatus,
    UUID joinedIntoRoomId,
    PartyStatus counterpartStatus,
    Instant counterpartCutoff) {}
