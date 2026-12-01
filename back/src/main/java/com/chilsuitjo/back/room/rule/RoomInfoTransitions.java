package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 호실 정보 고치기({@code EDIT_ROOM_INFO}, 03 A "호실 정보 고치기", 06 ROOM-1c·1d, #752).
 *
 * <p>호실을 만든 측이, 거주 중에, 상대에게 처음 알리거나 초대하기 전(반대쪽 자리가 비어 있음·번호만)에만 고친다. 아니면 {@code INVALID_STATE}다. 첫
 * 문자는 언제나 초대라서(03 B, 06 4-3 {@code POST /api/rooms}) 초대된 자리는 이 두 상태로 돌아오지 않는다. 고칠 값이 모두 지금과 같으면 입력
 * 오류라 {@code VALIDATION_FAILED}다.
 *
 * <p>고칠 값은 행동 payload {@value #AFTER}(측 {@value #SIDE}·법정동 {@value #REGION_CODE}·별칭 {@value
 * #ALIAS})에서 읽는다. 이전 행동 기록·해시는 바꾸지 않고, 바뀐 사실은 이 행동 한 줄로 남는다.
 *
 * <p>내 쪽 바꾸기는 저장(두 자리의 내용 맞바꾸기)과 조건을 #752에서 협의 중이라 아직 받지 않는다({@code INVALID_STATE}).
 *
 * <p>호실 상태를 바꾸지 않는 행동이라 {@code RoomTransitions.CHANGES}에 없고, 다시 계산({@code Replay})에서 접지 않는다.
 */
@Component
public class RoomInfoTransitions implements Transitions<RoomInfoState> {

  /** 고친 뒤 값(요청이 넣는다). */
  public static final String AFTER = "after";

  /** 고치기 전 값(저장이 넣는다). */
  public static final String BEFORE = "before";

  public static final String SIDE = "side";
  public static final String REGION_CODE = "regionCode";
  public static final String ALIAS = "alias";

  /** 아직 처음 알리거나 초대하지 않은 반대쪽 자리. */
  private static final Set<PartyStatus> NOT_TOLD =
      EnumSet.of(PartyStatus.EMPTY, PartyStatus.NUMBER_ONLY);

  @Override
  public RoomInfoState initial() {
    return new RoomInfoState(null, null, null, null, null, null);
  }

  @Override
  public RoomInfoState apply(RoomInfoState now, ActionEntry action) {
    if (action.type() != ActionType.EDIT_ROOM_INFO || !canEdit(now)) {
      throw invalidState();
    }
    Map<?, ?> after = action.payload().get(AFTER) instanceof Map<?, ?> map ? map : Map.of();
    PartySide side = after.get(SIDE) == null ? null : PartySide.valueOf(after.get(SIDE).toString());
    String regionCode = Objects.toString(after.get(REGION_CODE), null);
    String alias = Objects.toString(after.get(ALIAS), null);
    if (side == null || regionCode == null || alias == null) {
      throw new IllegalArgumentException("호실 정보 고치기 payload에 고칠 값이 없어요");
    }
    if (side != now.createdBySide()) {
      throw invalidState(); // 내 쪽 바꾸기는 #752 협의 뒤에 연다
    }
    if (regionCode.equals(now.regionCode()) && alias.equals(now.alias())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    return now.withInfo(side, regionCode, alias);
  }

  /**
   * 지금 호실 정보를 고칠 수 있나. {@link #apply}와 호실 상세 {@code availableActions}의 {@code info}(06 4-0 "서버의 같은
   * 함수")가 같이 쓴다. 거주 중, 호실을 만든 측, 반대쪽 자리가 비어 있음·번호만일 때다.
   */
  public static boolean canEdit(RoomInfoState now) {
    return now.status() == RoomStatus.LIVING
        && now.actorSide() != null
        && now.actorSide() == now.createdBySide()
        && NOT_TOLD.contains(now.counterpartStatus());
  }

  private static BusinessException invalidState() {
    return new BusinessException(ErrorCode.INVALID_STATE);
  }
}
