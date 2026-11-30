package com.chilsuitjo.back.inspection.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.AnswerPayload;
import com.chilsuitjo.back.action.rule.AnswerSupport;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.UnconfirmedPayload;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 점검 항목의 규칙(03 H "항목"·"상대의 확인", G "응답과 그 뒤"). 순수 함수다. 응답·보충은 공통 규칙({@code AnswerSupport})을 그대로 쓴다.
 *
 * <p>항목은 누구든 점검이 있는 동안 언제든 더하고 더하지 않은 쪽이 확인한다(03 H "빠뜨린 하자 더하기", 6-6 2번·6번, INSP-1d·1e). 작성 중에 상대가
 * 더한 항목은 기준 측이 작성 중에도 답한다(#286).
 */
@Component
public class InspectionItemTransitions implements Transitions<InspectionItemState> {

  private final Duration rerequestInterval;

  public InspectionItemTransitions(
      @Value("${app.rerequest.interval:7d}") Duration rerequestInterval) {
    this.rerequestInterval = rerequestInterval;
  }

  @Override
  public InspectionItemState initial() {
    return InspectionItemState.NONE;
  }

  @Override
  public InspectionItemState apply(InspectionItemState now, ActionEntry action) {
    return switch (action.type()) {
      case ADD_ITEM -> add(now, action);
      case RESPOND_ITEM -> respond(now, action);
      case SUPPLEMENT_ITEM -> supplement(now, action);
      case MARK_UNCONFIRMED -> markUnconfirmed(now, action);
      default -> throw new BusinessException(ErrorCode.INVALID_STATE);
    };
  }

  /**
   * 미확인 처리({@code MARK_UNCONFIRMED}, 서버, #392 Q1·#460): 그 방향(요청한 측 = 항목을 더한 측)의 확인 기다림 항목은 상대 미확인이
   * 된다. 행동 대상은 점검이라 그 점검의 모든 항목에 같은 행동이 들어오고, 다른 방향·이미 답한 항목·아직 없는 항목(뒤에 더해짐)은 그대로다. 실제 저장({@code
   * InspectionItemStateStore#markUnconfirmed})과 같은 판단이다.
   */
  static InspectionItemState markUnconfirmed(InspectionItemState now, ActionEntry action) {
    if (!now.exists()) {
      return now;
    }
    UnconfirmedPayload in = action.payloadAs(UnconfirmedPayload.class);
    return becomesUnconfirmed(now.addedBy(), now.status(), in.requestedBySide())
        ? now.withStatus(AckState.UNCONFIRMED)
        : now;
  }

  /** 이 방향의 미확인 처리로 이 항목이 상대 미확인이 되나: 요청한 측이 더했고 아직 확인 기다림. */
  public static boolean becomesUnconfirmed(
      PartySide addedBy, AckState status, PartySide requestedBySide) {
    return addedBy == requestedBySide && status == AckState.PENDING;
  }

  /**
   * 이 측이 지금 이 점검에 항목을 더할 수 있나(상세 조회의 {@code availableActions}, 06 4-0). {@link #apply}의 항목 더하기와 같은
   * 판단이다. 호실 단위 거절(정산 완료·공유 중단 등)은 여기서 보지 않는다({@code RoomGate.rejection}).
   *
   * <p>지금은 점검이 있고 측을 알면 늘 참이다: 작성 중·확인 요청·잠김 모두 누구든 더한다(INSP-1d·1e). 그래서 {@link #apply}는 이 판단을 따로
   * 부르지 않는다. 막을 점검 상태가 생기면 여기와 {@code add}를 함께 고친다.
   */
  public static boolean canAdd(InspectionStatus inspectionStatus, PartySide side) {
    return inspectionStatus != null && side != null;
  }

  /** 이 측이 지금 이 항목에 답할 수 있나({@link #apply}의 응답이 맞아요로 성공하는지와 같음). 호실 단위 거절은 보지 않는다. */
  public static boolean canRespond(InspectionItemState state, PartySide side) {
    return state.exists()
        && itemAnswerable(state)
        && !Boolean.TRUE.equals(state.hiddenFromActor())
        && AnswerSupport.canAnswer(state.answerable(), side);
  }

  /**
   * 이 측이 지금 이 항목을 보충할 수 있나(근거는 더한다고 봄, {@code AnswerSupport.canRerequest}). {@link #supplement}와 같은
   * 판단이다. 호실 단위 거절은 보지 않는다.
   */
  public boolean canSupplement(InspectionItemState state, PartySide side, Instant now) {
    return state.exists()
        && supplementable(state.inspectionStatus())
        && AnswerSupport.canRerequest(
            state.answerable(),
            side,
            !Boolean.FALSE.equals(state.canOpenConfirm()),
            now,
            rerequestInterval);
  }

  /** 다음에 보충할 수 있는 시각. 보충한 적이 없으면 null(지금 바로 됨). */
  public Instant nextRerequestAt(InspectionItemState state) {
    return AnswerSupport.nextRerequestAt(state.answerable(), rerequestInterval);
  }

  /**
   * 이 항목에 답할 수 있는 점검 상태: 확인 요청 뒤({@link #answerable}), 또는 작성 중이라도 기준 측이 아닌 쪽(상대)이 더한 항목이면 기준 측이 바로
   * 답한다(03 H "상대가 더한 것은 기준 측이 확인", 6-6 2번, #286). 기준 측이 작성 중에 쓴 항목은 확인 요청 때 함께 묻는다.
   */
  static boolean itemAnswerable(InspectionItemState state) {
    InspectionStatus status = state.inspectionStatus();
    return answerable(status)
        || (status == InspectionStatus.DRAFT
            && state.addedBy() != null
            && state.addedBy() != state.inspectionAuthor());
  }

  /** 확인 요청 뒤인 점검 상태. 잠긴 뒤에도 정산 완료 전까지 늦게 답한다(03 H). 모르면(재계산) 서버가 확인했다고 본다. */
  static boolean answerable(InspectionStatus status) {
    return status == null
        || status == InspectionStatus.REQUESTED
        || status == InspectionStatus.LOCKED;
  }

  /**
   * 항목을 보충할 수 있는 점검 상태: 확인 요청 중. 잠긴 뒤에는 이미 있는 항목의 내용을 고치기로만 바꾸므로 보충으로 다시 확인을 받지 않는다(03 H "잠긴 뒤",
   * #272 리뷰). 늦은 응답({@link #answerable})과 다르다. 모르면(재계산) 서버가 확인했다고 본다.
   */
  static boolean supplementable(InspectionStatus status) {
    return status == null || status == InspectionStatus.REQUESTED;
  }

  /**
   * 항목 더하기: 사용자가 적은 하자 하나(부위 + 설명 + 사진, 03 H "항목"). 확인 기다림에서 시작하고 더한 측이 기록한 측이다. 누구든 점검이 있는 동안(작성
   * 중·확인 요청·잠김) 더하고, 점검 상태는 바뀌지 않는다(잠긴 뒤 추가여도 잠금은 그대로, INSP-1e). 점검 상태를 모르면(재계산) 그때 서버가 확인했다고 본다.
   */
  private static InspectionItemState add(InspectionItemState now, ActionEntry action) {
    if (now.exists() || action.actorSide() == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    return new InspectionItemState(
        now.inspectionStatus(),
        now.inspectionAuthor(),
        AckState.PENDING,
        action.actorSide(),
        1,
        null,
        null,
        null);
  }

  /**
   * 항목 응답(06 4-7 {@code respond}): 확인 요청 뒤에만(작성 중이면 {@code INVALID_STATE}, 상대가 더한 항목은 작성 중에도,
   * {@link #itemAnswerable}), 답하는 사람에게 보이는 항목만(작성 중에 가려졌거나 공유를 그만둔 뒤라 보이지 않으면 {@code
   * INVALID_STATE}, 불변식 18). 그 뒤는 공통 순서다({@code AnswerSupport.answer}: 상대 측 → 판 번호 → 맞아요는 끝 →
   * 보류·이견에서는 맞아요로만 → 사유 필수). 사유는 행동 기록의 {@code reason}이다.
   */
  private static InspectionItemState respond(InspectionItemState now, ActionEntry action) {
    if (!now.exists() || !itemAnswerable(now) || Boolean.TRUE.equals(now.hiddenFromActor())) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    AnswerPayload in = action.payloadAs(AnswerPayload.class);
    AckState next =
        AnswerSupport.answer(
            now.answerable(),
            action.actorSide(),
            in.answer(),
            action.reason(),
            action.seenVersionNo());
    return now.withStatus(next);
  }

  /**
   * 보충하고 다시 확인 요청(06 4-7 {@code supplement}): 확인 요청 중인 점검에서만(잠긴 뒤면 {@code INVALID_STATE}, 03 H "잠긴
   * 뒤"), 항목을 더한 측만, 보류·이견일 때만, 지금 점검 확인 요청을 열 수 있을 때만, 7일에 한 번({@code AnswerSupport.rerequest}).
   * 근거(사진이나 설명)는 서비스가 pipeline 전에 본다. 항목은 확인 기다림으로 돌아간다.
   */
  private InspectionItemState supplement(InspectionItemState now, ActionEntry action) {
    if (!now.exists() || !supplementable(now.inspectionStatus())) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    AnswerSupport.Rerequested result =
        AnswerSupport.rerequest(
            now.answerable(),
            action.actorSide(),
            true,
            !Boolean.FALSE.equals(now.canOpenConfirm()),
            action.createdAt(),
            rerequestInterval);
    return now.withStatus(result.state()).withLastRerequestAt(result.rerequestedAt());
  }
}
