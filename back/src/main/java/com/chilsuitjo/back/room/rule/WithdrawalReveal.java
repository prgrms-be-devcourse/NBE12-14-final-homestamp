package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.ActionType.Area;
import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 탈퇴로 남은 사람에게 "이제 보이는" 기록(03 6-4 "상대가 탈퇴한 뒤 남은 사람", #370 Q11, decisions 2026-11-30 #314 선행 계약 4,
 * #314 7308035785 2번·7313832422 1번). 하나라도 있으면 상대 탈퇴 알림이 {@code COUNTERPART_WITHDRAWN_REVEALED}가 되고,
 * 탈퇴 전 안내(06 KEEP-4e {@code revealedRecords})가 그 수를 보여 준다. 두 곳이 이 규칙 하나를 쓴다.
 *
 * <p>남은 사람이 지금 공유를 그만둔 채일 때, 탈퇴자가 그 그만둔 시각 <b>뒤</b>에 남긴 {@link #COUNTED} 행동이다. 탈퇴자도 그만둔 채면 그 시각
 * <b>까지</b>만 본다(그 뒤 기록은 탈퇴 기준 시각 {@code RoomParties.departedCutoff()}로 계속 빠짐, #579).
 *
 * <p>세는 행동은 수리·고친 내용·돈·점검·정산 영역의 행동 가운데 원래 양쪽에 보이던 것({@code ActionVisibility.SHOWN_TO_BOTH}: 거주
 * 종료·정산 끝내기·자동 마감)을 뺀 목록이다. 호실·부위·링크·통지 영역과 사진 영역(숨김·표시·지우기. 지운 사진은 공유 중단과 상관없이 양쪽에 같은 표시로 보임, 불변식
 * 16)은 세지 않는다({@link #NOT_COUNTED}). 시험이 두 목록의 합이 모든 행동 종류와 같은지, {@code SHOWN_TO_BOTH}와 겹치지 않는지 본다.
 */
public final class WithdrawalReveal {

  /** 원래 양쪽에 보이던 행동(거주 종료와 정산 끝내기, 불변식 18). {@code ActionVisibility.SHOWN_TO_BOTH}와 같다(시험이 확인). */
  static final Set<ActionType> SHOWN_TO_BOTH =
      EnumSet.of(
          ActionType.MOVE_OUT,
          ActionType.REQUEST_END,
          ActionType.CONFIRM_END,
          ActionType.REJECT_END,
          ActionType.CONFIRM_FINISH,
          ActionType.FINISH_ALONE,
          ActionType.AUTOCLOSE);

  private static final Set<Area> RECORD_AREAS =
      EnumSet.of(Area.REPAIR, Area.CORRECTION, Area.MONEY, Area.INSPECTION, Area.SETTLEMENT);

  /** 세는 행동: 새 기록·답·상태를 남겨 상대가 그만둔 동안 보이지 않던 것. */
  public static final Set<ActionType> COUNTED =
      Arrays.stream(ActionType.values())
          .filter(type -> RECORD_AREAS.contains(type.area()))
          .filter(type -> !SHOWN_TO_BOTH.contains(type))
          .collect(Collectors.toCollection(() -> EnumSet.noneOf(ActionType.class)));

  /** 세지 않는 행동: 위 목록 밖의 모든 행동. */
  public static final Set<ActionType> NOT_COUNTED =
      Arrays.stream(ActionType.values())
          .filter(type -> !COUNTED.contains(type))
          .collect(Collectors.toCollection(() -> EnumSet.noneOf(ActionType.class)));

  private WithdrawalReveal() {}

  /** 하나라도 있나. 탈퇴 알림의 {@code revealed}. */
  public static boolean revealed(
      List<ActionEntry> roomActions,
      PartySide withdrawerSide,
      Instant withdrawerStoppedAt,
      Instant remainingStoppedAt) {
    return count(roomActions, withdrawerSide, withdrawerStoppedAt, remainingStoppedAt) > 0;
  }

  /**
   * @param roomActions 이 호실의 행동 전체({@code ActionReader.findByRoom})
   * @param withdrawerSide 탈퇴하는 측
   * @param withdrawerStoppedAt 탈퇴자의 지금 공유 중단 시각. 공유 중이면 null
   * @param remainingStoppedAt 남은 사람의 지금 공유 중단 시각. 공유 중이면 null(그러면 늘 0)
   * @return 세는 행동 수(06 KEEP-4e {@code revealedRecords}의 단위)
   */
  public static int count(
      List<ActionEntry> roomActions,
      PartySide withdrawerSide,
      Instant withdrawerStoppedAt,
      Instant remainingStoppedAt) {
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    if (remainingStoppedAt == null) {
      return 0;
    }
    return (int)
        roomActions.stream()
            .filter(entry -> entry.actorSide() == withdrawerSide)
            .filter(entry -> COUNTED.contains(entry.type()))
            .filter(entry -> entry.createdAt().isAfter(remainingStoppedAt))
            .filter(entry ->
                withdrawerStoppedAt == null || !entry.createdAt().isAfter(withdrawerStoppedAt))
            .count();
  }
}
