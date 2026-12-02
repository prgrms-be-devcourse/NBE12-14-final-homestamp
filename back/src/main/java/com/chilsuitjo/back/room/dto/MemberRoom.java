package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.rule.RoomStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * 이 회원이 당사자인 호실 하나(홈 {@code GET /api/me/home}이 호실마다 읽을 범위, #369·#370 A-8). 다른 도메인과 주고받는 값이다.
 *
 * @param roomRecordId 호실 기록
 * @param mySide 이 호실에서 내 측
 * @param status 호실 상태. 정산 완료 호실을 뺄지는 부르는 쪽이 정한다
 * @param joinedAway 합류 전 기록(나만 읽음, 03 3-1). 내 호실 목록의 {@code joinedAway}와 같다
 * @param sharingStopped 공유 중단 제한이 살아 있는지. **누가 그만뒀든** 참이고, 상대가 탈퇴했으면 제한이 풀려 거짓이다(03 B, 06 CONS-3p).
 *     {@code asOf != null}과 같다. 내가 그만뒀는지만 보는 {@code RoomGate.mySharingStopped}와 다르다
 * @param asOf 이 회원에게 보이는 범위를 고정하는 시각(두 측 중 이른 공유 중단 시각, 불변식 18). 호실 상세의 {@code asOf}와 같다. 제한이 없으면
 *     null. 상대가 탈퇴했으면 null이다(탈퇴 기준 시각을 담는 {@code RoomAccess.counterpartCutoff}와 다름)
 * @param autocloseDueAt 정산 자동 마감 예정 시각. 호실 상세 {@code autocloseDueAt}과 같은 규칙이다({@code
 *     room_record.autoclose_due_at} 그대로, 거주 종료일 때만, 거주 중·정산 완료면 null, #819·#821 A 7334773263)
 * @param endedAt 거주 종료 시각({@code room_record.ended_at} 그대로, 호실 상세 {@code endedAt}과 같음). 거주 중이면
 *     null, 정산 완료 뒤에도 남는다. 거주 종료 안내 문장의 날짜다(#821)
 */
public record MemberRoom(
    UUID roomRecordId,
    PartySide mySide,
    RoomStatus status,
    boolean joinedAway,
    boolean sharingStopped,
    Instant asOf,
    Instant autocloseDueAt,
    Instant endedAt) {}
