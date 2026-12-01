package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType.Area;
import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 탈퇴로 남은 사람에게 "이제 보이는" 기록이 있나(03 6-4 "상대가 탈퇴한 뒤 남은 사람", #370 Q11, decisions 2026-11-30 #314 선행 계약
 * 4, #314 7308035785 2번). 참이면 상대 탈퇴 알림이 {@code COUNTERPART_WITHDRAWN_REVEALED}가 되어 "공유를 그만뒀던 동안 남긴
 * 기록도 이제 보여요"를 더한다.
 *
 * <p>남은 사람이 지금 공유를 그만둔 채이고, 탈퇴자가 그 그만둔 시각 <b>뒤</b>에 기록을 남겼으면 참이다. 탈퇴자도 그만둔 채면 그 시각 <b>까지</b>만 본다(그
 * 뒤 기록은 탈퇴 기준 시각 {@code RoomParties.departedCutoff()}로 계속 빠짐, #579). 그래서 공개 시각 채우기({@code
 * ShownOnWithdrawal}, #580)와 같은 범위를 본다.
 *
 * <p>기록은 수리·고친 내용·돈·점검·정산 영역의 행동이다({@link #RECORD_AREAS}). 호실·부위(두 측이 함께 쓰는 호실 상태, 공유 중단과 상관없이 보임),
 * 링크·통지(기록이 아님), 사진 숨김·표시·지우기(이미 있던 사진의 표시)는 세지 않는다. 행동 기록만으로 판단하므로 지운 사진만 붙은 기록도 센다(애매하면 보이는 쪽으로,
 * 건수를 적지 않아 드러나는 것이 없다).
 */
public final class WithdrawalReveal {

  /** 새 기록을 남기는 영역. */
  public static final Set<Area> RECORD_AREAS =
      EnumSet.of(Area.REPAIR, Area.CORRECTION, Area.MONEY, Area.INSPECTION, Area.SETTLEMENT);

  private WithdrawalReveal() {}

  /**
   * @param roomActions 이 호실의 행동 전체({@code ActionReader.findByRoom})
   * @param withdrawerSide 탈퇴하는 측
   * @param withdrawerStoppedAt 탈퇴자의 지금 공유 중단 시각. 공유 중이면 null
   * @param remainingStoppedAt 남은 사람의 지금 공유 중단 시각. 공유 중이면 null(그러면 늘 거짓)
   */
  public static boolean revealed(
      List<ActionEntry> roomActions,
      PartySide withdrawerSide,
      Instant withdrawerStoppedAt,
      Instant remainingStoppedAt) {
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    if (remainingStoppedAt == null) {
      return false;
    }
    return roomActions.stream()
        .filter(entry -> entry.actorSide() == withdrawerSide)
        .filter(entry -> RECORD_AREAS.contains(entry.type().area()))
        .filter(entry -> entry.createdAt().isAfter(remainingStoppedAt))
        .anyMatch(entry ->
            withdrawerStoppedAt == null || !entry.createdAt().isAfter(withdrawerStoppedAt));
  }
}
