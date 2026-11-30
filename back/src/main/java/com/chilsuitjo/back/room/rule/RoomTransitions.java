package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 호실 기록 상태 전이(03 A). 호실 기록 만들기({@code CREATE_ROOM})와 거주 종료(06 ROOM-9)를 받는다.
 *
 * <p>정산 완료(SETTLED)는 여기서 다루지 않는다. 정산 행동({@code CONFIRM_FINISH}·{@code FINISH_ALONE}·{@code
 * AUTOCLOSE})의 결과라 {@code SettlementTransitions}가 판단하고 {@code RoomSettlement.settle}이 행에
 * 쓴다(decisions 2026-11-28). 그래서 이 함수로 호실 행동 기록만 접으면 정산 완료 호실도 거주 종료로 나오고, 정산 완료 여부는 행의 상태(또는 정산 행동
 * 기록)로 본다.
 *
 * <p>거주 종료(03 A "이사함 기록", 3장 권한 표):
 *
 * <ul>
 *   <li>{@code MOVE_OUT}: 세입자 측이면 바로 거주 종료. 집주인 측은 물을 세입자가 없을 때만({@link
 *       RoomState#landlordEndsAlone}). 측이 없는(서버) {@code MOVE_OUT}은 거주 종료 요청이 미확인이 되어 적용하는 딸린
 *       행동뿐이다(#370 A-10, {@link #canApplyUnconfirmed}). 그 밖의 서버 {@code MOVE_OUT}은 거절한다
 *   <li>{@code REQUEST_END}: 집주인 측. 세입자가 답할 수 있어야 하고(연결됨·공유 중단) 이미 보낸 요청이 없어야 한다. 거주 중 그대로
 *   <li>{@code CONFIRM_END}: 세입자 측이 열린 거주 종료 요청에 "맞아요" → 거주 종료
 *   <li>{@code REJECT_END}: 세입자 측이 "아직 살고 있어요"(사유 필수) → 거주 중 그대로
 * </ul>
 *
 * <p>모두 거주 중일 때만 된다. 거주 종료를 되돌리는 전이는 없다(03 6-3 "남는 한계"). 맞지 않으면 {@code INVALID_STATE}다.
 */
@Component
public class RoomTransitions implements Transitions<RoomState> {

  /** 혼자 남긴 {@code MOVE_OUT}의 혼자 진행 이유 payload 키(05 2-3, {@code CLOSE_ALONE}과 같은 키). */
  public static final String SOLO_REASON = "solo_reason";

  /** 서버 {@code MOVE_OUT}(미확인 뒤 적용) payload의 미확인이 된 거주 종료 요청 키(#370 A-10, 05 2-3 payload). */
  public static final String RESPONSE_REQUEST_ID = "responseRequestId";

  /** 서버 {@code MOVE_OUT}의 {@code solo_reason} 값. 세입자가 확인하지 않은 채 적용됐다(화면 "세입자 확인 없이 적용"). */
  public static final String UNCONFIRMED = "UNCONFIRMED";

  /**
   * 호실 기록 상태를 바꾸는 행동. 호실 행동 기록을 이것만 골라 {@code Replay.fold}로 접으면 행의 상태(거주 중·거주 종료)가 나온다(정산 완료는 클래스
   * 설명대로 여기 없음). 미확인 뒤 적용의 딸린 서버 {@code MOVE_OUT}도 같은 전이로 접힌다(decisions 2026-11-17 보완, #363).
   */
  public static final Set<ActionType> CHANGES =
      Set.of(
          ActionType.CREATE_ROOM,
          ActionType.MOVE_OUT,
          ActionType.REQUEST_END,
          ActionType.CONFIRM_END,
          ActionType.REJECT_END);

  @Override
  public RoomState initial() {
    return new RoomState(null);
  }

  @Override
  public RoomState apply(RoomState now, ActionEntry action) {
    return switch (action.type()) {
      case CREATE_ROOM -> {
        if (now.status() != null) {
          throw invalidState();
        }
        yield new RoomState(RoomStatus.LIVING); // 03 A: [*] → 거주 중
      }
      case MOVE_OUT -> {
        if (action.actorSide() == null) {
          if (!canApplyUnconfirmed(now, action)) {
            throw invalidState(); // 측이 없는 MOVE_OUT은 조건 없이 거주 종료가 되므로 미확인 적용만 받는다
          }
          yield now.withStatus(RoomStatus.ENDED, false);
        }
        if (!canMoveOut(now, action.actorSide())) {
          throw invalidState(); // 물을 세입자가 있으면 거주 종료 요청이다
        }
        yield now.withStatus(RoomStatus.ENDED, false);
      }
      case REQUEST_END -> {
        if (!canRequestEnd(now, action.actorSide())) {
          throw invalidState();
        }
        yield now.withStatus(RoomStatus.LIVING, true);
      }
      case CONFIRM_END -> {
        if (!canAnswerEnd(now, action.actorSide())) {
          throw invalidState();
        }
        yield now.withStatus(RoomStatus.ENDED, false);
      }
      case REJECT_END -> {
        if (!canAnswerEnd(now, action.actorSide())) {
          throw invalidState();
        }
        if (action.reason() == null || action.reason().isBlank()) {
          throw new BusinessException(ErrorCode.REASON_REQUIRED);
        }
        yield now.withStatus(RoomStatus.LIVING, false);
      }
      default -> throw invalidState();
    };
  }

  /**
   * 이 측이 지금 {@code MOVE_OUT}(바로 거주 종료)을 남길 수 있나. {@link #apply}와 호실 상세 {@code availableActions}(06
   * 4-0)가 같이 쓴다. 집주인 측은 물을 세입자가 없을 때만이다({@link RoomState#landlordEndsAlone}).
   */
  public static boolean canMoveOut(RoomState now, PartySide side) {
    return now.status() == RoomStatus.LIVING
        && !(side == PartySide.LANDLORD && Boolean.FALSE.equals(now.landlordEndsAlone()));
  }

  /**
   * 측이 없는(서버) {@code MOVE_OUT}이 미확인 뒤 적용인가(#370 A-10 (1)). 거주 중이고, 열린 거주 종료 요청이 있고(다시 계산할 때는 앞의
   * {@code REQUEST_END}로 알고, 모르면 보지 않음), payload에 {@code solo_reason = UNCONFIRMED}와 미확인이 된 요청 ID가
   * 있어야 한다. 그 요청이 정말 방금 미확인이 된 이 호실의 가장 최근 요청인지는 잠근 뒤 room 리스너가 본다({@code
   * RoomEndUnconfirmedListener}).
   */
  public static boolean canApplyUnconfirmed(RoomState now, ActionEntry action) {
    Object reason = action.payload().get(SOLO_REASON);
    Object requestId = action.payload().get(RESPONSE_REQUEST_ID);
    return now.status() == RoomStatus.LIVING
        && !Boolean.FALSE.equals(now.endRequestOpen())
        && reason != null
        && UNCONFIRMED.equals(reason.toString())
        && requestId != null
        && !requestId.toString().isBlank();
  }

  /** 이 측이 지금 거주 종료 요청({@code REQUEST_END})을 보낼 수 있나. 집주인 측, 답할 수 있는 세입자, 아직 열린 요청 없음. */
  public static boolean canRequestEnd(RoomState now, PartySide side) {
    return now.status() == RoomStatus.LIVING
        && side == PartySide.LANDLORD
        && !Boolean.FALSE.equals(now.tenantAnswers())
        && !Boolean.TRUE.equals(now.endRequestOpen());
  }

  /** 이 측이 지금 거주 종료 요청에 답할 수 있나({@code CONFIRM_END}·{@code REJECT_END}). 세입자 측, 열린 요청 있음. */
  public static boolean canAnswerEnd(RoomState now, PartySide side) {
    return now.status() == RoomStatus.LIVING
        && side == PartySide.TENANT
        && !Boolean.FALSE.equals(now.endRequestOpen());
  }

  private static BusinessException invalidState() {
    return new BusinessException(ErrorCode.INVALID_STATE);
  }
}
