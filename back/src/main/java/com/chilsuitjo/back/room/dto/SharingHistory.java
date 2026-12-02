package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.RoomStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 설정 공유 내역의 한 호실(06 4-2 {@code GET /api/me/sharing}, S-18 "공유 내역", CONS-2·3). 읽기만 한다. 공유 그만두기·다시
 * 공유하기 버튼은 {@code availableActions}다. 그만둔 결과는 알림함의 결과 알림({@code SHARING_STOPPED}, 건수 없이 기간만)이 보여 주고
 * 여기에는 담지 않는다(#314 7308035785).
 *
 * @param roomId 호실 기록 ID
 * @param roomStatus 호실 상태
 * @param mySide 이 호실에서 내 측
 * @param myStatus 내 자리 상태. 공유를 그만뒀으면 {@code SHARING_STOPPED}
 * @param counterpartStatus 상대 자리 상태. 상대가 공유를 그만둔 것은 상태로만 알린다(그 시각은 주지 않음)
 * @param joinedAway 합류 전 기록(쓴 사람만 읽음, 03 3-1)
 * @param sharingStoppedAt 내가 지금 공유를 그만둔 시각. 아니면 null
 * @param history 내가 이 호실에 남긴 공유 동의·그만두기·다시 공유 행동, 시각 순
 * @param availableActions 지금 누를 수 있는 공유 행동({@code stop-sharing}·{@code resume-sharing}). 호실 상세와 같은
 *     판단이다
 */
public record SharingHistory(
    UUID roomId,
    String alias,
    RoomRegion region,
    RoomStatus roomStatus,
    PartySide mySide,
    PartyStatus myStatus,
    PartyStatus counterpartStatus,
    boolean joinedAway,
    Instant sharingStoppedAt,
    List<SharingEvent> history,
    List<String> availableActions) {}
