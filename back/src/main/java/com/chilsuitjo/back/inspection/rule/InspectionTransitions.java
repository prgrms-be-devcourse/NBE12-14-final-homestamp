package com.chilsuitjo.back.inspection.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 점검의 규칙(03 H, 09 2장 {@code rule/}). 지금 상태와 행동으로 다음 상태를 정하는 순수 함수다. Repository·{@code Clock}·다른
 * 서비스를 부르지 않는다. 시각은 {@code action.createdAt()}이다.
 *
 * <p>정산 완료·합류 전 기록·내 공유 중단은 pipeline이 먼저 막는다(09 3-1 순서 3).
 *
 * <p>지금은 입주·퇴거 점검 시작(INSP-1a·2·3), 확인 요청(INSP-1f), 미확인 처리({@code MARK_UNCONFIRMED}, 서버), 서버
 * 잠금({@code LOCK}, INSP-1b·1c·1d), 회원의 혼자 잠그기({@code LOCK}, INSP-1g, 서버 잠금과 함께 퇴거 점검도 같은 규칙
 * INSP-3a), 퇴거 점검 마침({@code FINISH_INSPECTION}, INSP-3), 부위 사진 더하기({@code ADD_PART_PHOTO}, 상태 그대로)가
 * 있다. 다른 행동은 {@code INVALID_STATE}다.
 */
@Component
public class InspectionTransitions implements Transitions<InspectionState> {

  /** 점검 상태를 바꾸는 행동. 보이는 범위를 다시 계산할 때({@code Replay.fold}) 이 행동만 넣는다. */
  public static final Set<ActionType> CHANGES =
      Set.of(
          ActionType.START_INSPECTION,
          ActionType.REQUEST_INSPECTION_CONFIRM,
          ActionType.MARK_UNCONFIRMED,
          ActionType.LOCK);

  /** 작성 중이 이만큼 지나면 상대도 확인 요청을 보낼 수 있다({@code inspection.draft.stale-after}, 06 0-1). */
  private final Duration draftStaleAfter;

  /** 시작 시각을 날짜로 바꿀 때 쓰는 시간대({@code app.zone}). 입주일과 같은 달력으로 늦었는지 본다(INSP-2a). */
  private final ZoneId zone;

  public InspectionTransitions(
      @Value("${app.inspection.draft.stale-after:7d}") Duration draftStaleAfter,
      @Value("${app.zone}") ZoneId zone) {
    this.draftStaleAfter = Objects.requireNonNull(draftStaleAfter, "draftStaleAfter");
    this.zone = Objects.requireNonNull(zone, "zone");
  }

  @Override
  public InspectionState initial() {
    return InspectionState.NONE;
  }

  @Override
  public InspectionState apply(InspectionState now, ActionEntry action) {
    return switch (action.type()) {
      case START_INSPECTION -> start(now, action);
      case REQUEST_INSPECTION_CONFIRM -> requestConfirm(now, action);
      case MARK_UNCONFIRMED -> markUnconfirmed(now);
      // 서버 LOCK(주체 측 없음)은 항목 응답으로 잠김, 회원 LOCK은 혼자 잠그기뿐이다(#392). 회원 LOCK의 payload에는 늘 solo_reason이
      // 있어 측으로 나눈 것과 "solo_reason이 있으면 SOLO"는 같은 구분이다. 회원 LOCK 경로를 새로 더하면 여기서 나눈다
      case LOCK -> action.actorSide() == null ? lock(now) : lockAlone(now);
      case FINISH_INSPECTION -> finish(now, action);
      case ADD_PART_PHOTO -> addPartPhoto(now);
      default -> throw new BusinessException(ErrorCode.INVALID_STATE);
    };
  }

  /**
   * 이 측이 지금 확인 요청을 보낼 수 있나(상세 조회의 {@code availableActions}, 06 4-0). {@link #apply}의 확인 요청과 같은
   * 판단이다. 처음 요청(작성 중)과 [확인 요청] 다시(#314 Q6)를 모두 본다. 다시 요청은 {@code state}가 그 판단을 담은 지금 상태({@code
   * InspectionStateStore.currentForRequest})여야 하고, 담지 않았으면 거짓이다. 호실 단위 거절(정산 완료·공유 중단 등)은 여기서 보지
   * 않는다({@code RoomGate.rejection}).
   *
   * @param now 지금 시각(작성 중 기간 판단). 행동이 아니라 조회라서 부르는 쪽이 {@code Clock}으로 넘긴다
   */
  public boolean canRequestConfirm(InspectionState state, PartySide side, Instant now) {
    return requestAllowed(state, side, now) || rerequestAllowed(state, side);
  }

  /**
   * 확인 요청을 받을 수 있나. 버튼({@link #canRequestConfirm})과 실제 요청({@link #apply})이 이 함수 하나를 쓴다(06 4-0 "버튼과
   * 실제 요청은 서버의 같은 함수"). 거절은 모두 {@code INVALID_STATE}라 참·거짓으로 충분하다.
   *
   * <ul>
   *   <li>있는 점검이고 작성 중이며 행동하는 측을 안다
   *   <li>기준 측이거나, 시작 뒤 {@code inspection.draft.stale-after}가 지났다(이상). 이 기간은 요청할 때만 지금 설정으로 보고,
   *       재계산이면 기록된 요청을 그때 유효했던 것으로 다룬다({@link InspectionState#atRequest}, #234 리뷰)
   *   <li>지금 호실 단계에서 점검 확인 요청을 열 수 없다고 확인되지 않았다
   * </ul>
   */
  private boolean requestAllowed(InspectionState state, PartySide side, Instant at) {
    return state.exists()
        && state.status() == InspectionStatus.DRAFT
        && side != null
        && (side == state.authorSide() || !state.atRequest() || draftIsStale(state, at))
        && !state.confirmBlocked();
  }

  /**
   * [확인 요청] 다시(#314 Q6, 03 6-6 8번)를 받을 수 있나. 공유 중단으로 닫힌 점검 확인 요청은 자동으로 되살리지 않고, 다시 공유한 뒤 그 방향을 쓴
   * 측(요청한 측 = 누른 측)이 눌러 새 요청으로 연다. 점검 상태는 그대로다.
   *
   * <ul>
   *   <li>있는 점검이고 작성 중이 아니며(확인 요청·잠김) 행동하는 측을 안다. 작성 중의 [확인 요청]은 상태를 바꾸는 처음 요청이라, 재계산이 두 요청을 점검 상태로
   *       나눌 수 있게 다시 요청은 작성 중에 받지 않는다
   *   <li>지금 호실 단계에서 점검 확인 요청을 열 수 없다고 확인되지 않았다
   *   <li>그 측 방향을 다시 물을 수 있다({@link InspectionState#canRerequest}). 판단(그 방향의 마지막 요청이 공유 중단으로 닫힘,
   *       상대에게 물을 수 있음, 답을 기다리는 것이 남음)은 {@code InspectionStateStore}가 한다. 재계산이면 모르고, 기록된 행동은 그때 서버가
   *       이미 확인했다
   * </ul>
   */
  private static boolean rerequestAllowed(InspectionState state, PartySide side) {
    return state.exists()
        && state.status() != InspectionStatus.DRAFT
        && side != null
        && !state.confirmBlocked()
        && (!state.atRequest() || Boolean.TRUE.equals(state.canRerequest()));
  }

  /**
   * 이 종류의 점검을 지금 시작할 수 있나(호실 상세 {@code availableActions}의 {@code inspections}, 06 4-3). {@link
   * #apply}의 시작과 같은 판단({@link #startRejection})이다. 입주일을 함께 보낼지는 화면이 호실 입주일로 정하므로 보지 않는다. 호실 단위
   * 거절(정산 완료·공유 중단 등)은 여기서 보지 않는다({@code RoomGate.rejection}).
   */
  public boolean canStart(InspectionState now, InspectionKind kind) {
    return startRejection(now, kind) == null;
  }

  /**
   * 시작을 막는 상태 규칙. 버튼({@link #canStart})과 실제 요청({@link #start})이 이 함수를 같이 쓴다(06 4-0 "버튼과 실제 요청은 서버의
   * 같은 함수"). 이미 같은 종류의 점검이 있으면 {@code INSPECTION_EXISTS}, 거주 종료 뒤 입주 점검이면 {@code INVALID_STATE}, 막지
   * 않으면 null이다.
   */
  private static ErrorCode startRejection(InspectionState now, InspectionKind kind) {
    if (now.exists()) {
      return ErrorCode.INSPECTION_EXISTS;
    }
    if (kind == InspectionKind.MOVE_IN && Boolean.TRUE.equals(now.roomEnded())) {
      return ErrorCode.INVALID_STATE;
    }
    return null;
  }

  /** 상대도 확인 요청을 보낼 수 있게 되는 시각(화면의 "작성 중이에요 · 8일째"). 시작 시각을 모르면 null. */
  public Instant counterpartCanRequestAt(InspectionState state) {
    return state.startedAt() == null ? null : state.startedAt().plus(draftStaleAfter);
  }

  /**
   * 점검 시작: 먼저 시작한 측이 기준 기록을 쓰고 작성 중에서 시작한다(03 H "입주 점검 기준 기록"). 호실을 잠근 뒤 읽으므로 동시에 시작해도 먼저 저장된 쪽만
   * 기준이 되고 나머지는 {@code INSPECTION_EXISTS}다(1-3).
   *
   * <p>입주일(06 4-7, INSP-2b): 호실 입주일이 비어 있으면 함께 보내야 하고({@code MOVE_IN_DATE_REQUIRED}), 이미 있으면 보내지
   * 않는다({@code VALIDATION_FAILED}: 입주일을 바꾸는 것은 고치기, 03 H "늦은 입주 점검"). 그래서 payload의 입주일은 늘 "이 행동이 채운
   * 값"이다.
   *
   * <p>거주 종료 뒤에는 입주 점검을 새로 시작하지 않는다({@code INVALID_STATE}, 03 A "상태별로 할 수 있는 일"에 없음).
   *
   * <p>늦은 입주 점검(INSP-2a): 시작한 날({@code app.zone} 달력)이 입주일보다 뒤면 누가 쓰든 {@code late}다. 입주일 당일은 늦지 않다.
   * 입주일은 이 행동이 채운 값, 없으면 호실에 이미 있던 값이다.
   *
   * <p>퇴거 점검(INSP-3, 03 H "퇴거 점검"): 입주 점검과 같은 규칙으로 하나만, 먼저 시작한 측이 기준이다. 입주 점검이 없어도 시작한다(살다가 가입한
   * 경우). 거주 종료 뒤에도 정산 완료 전이면 시작한다(03 A "사진 올리기"에 퇴거 점검, 정산 완료는 pipeline이 막음). 입주일은 입주 점검만 채우므로 보내면
   * {@code VALIDATION_FAILED}이고 늦은 표시는 붙지 않는다.
   */
  private InspectionState start(InspectionState now, ActionEntry action) {
    if (now.exists()) {
      throw new BusinessException(ErrorCode.INSPECTION_EXISTS);
    }
    if (action.actorSide() == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    StartInspectionPayload in = action.payloadAs(StartInspectionPayload.class);
    boolean dateGiven = in.moveInDate() != null;
    if (in.kind() == InspectionKind.MOVE_OUT) {
      if (dateGiven) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
      return started(now, action, in.kind(), now.moveInDateMissing(), false);
    }
    ErrorCode rejection = startRejection(now, in.kind());
    if (rejection != null) {
      throw new BusinessException(rejection);
    }
    if (Boolean.TRUE.equals(now.moveInDateMissing()) && !dateGiven) {
      throw new BusinessException(ErrorCode.MOVE_IN_DATE_REQUIRED);
    }
    if (Boolean.FALSE.equals(now.moveInDateMissing()) && dateGiven) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    LocalDate moveInDate = dateGiven ? LocalDate.parse(in.moveInDate()) : now.moveInDate();
    Boolean late =
        moveInDate == null
            ? null
            : action.createdAt().atZone(zone).toLocalDate().isAfter(moveInDate);
    return started(now, action, in.kind(), now.moveInDateMissing() == null ? null : false, late);
  }

  private static InspectionState started(
      InspectionState now,
      ActionEntry action,
      InspectionKind kind,
      Boolean moveInDateMissing,
      Boolean late) {
    return new InspectionState(
        kind,
        InspectionStatus.DRAFT,
        action.actorSide(),
        action.createdAt(),
        moveInDateMissing,
        now.roomEnded(),
        now.canOpenConfirm(),
        null,
        late,
        null,
        null);
  }

  /**
   * 확인 요청(06 4-7, INSP-1f): 작성 중 → 확인 요청. 기준 측은 작성 중이면 언제든, 상대 측은 시작 뒤 {@code
   * inspection.draft.stale-after}가 지나야 "지금까지 쓴 것으로" 보낼 수 있다(03 6-6 2번, 그 전이면 {@code
   * INVALID_STATE}). 항목이 없어도 보낸다("하자 기록 없음", 03 H "잠기는 조건"). 지금 호실 단계에서 점검 확인 요청을 열 수 없으면 {@code
   * INVALID_STATE}다.
   *
   * <p>누가 눌렀든 요청한 측은 기준 측이다(답하는 측의 반대가 요청한 측, {@code WaitService.answered}, #218에서 정함). 그 요청을 실제로
   * 열지는 상대가 볼 수 있는지에 따라 {@code save}가 정한다.
   *
   * <p>판단은 버튼과 같은 {@link #requestAllowed}다. 작성 중 기간은 요청할 때만 지금 설정으로 보고, 재계산이면 기록된 요청을 그때 유효했던 것으로
   * 다룬다: 설정을 바꾼 뒤에도 과거 점검이 같은 상태로 다시 계산돼야 해서다(#234 리뷰).
   *
   * <p>작성 중이 아닌 점검이면 [확인 요청] 다시({@link #rerequestAllowed}, #314 Q6)다. 상태는 그대로이고 누른 측 방향의 요청을 새로 여는
   * 일은 {@code save}가 한다. 둘 다 아니면 {@code INVALID_STATE}다.
   */
  private InspectionState requestConfirm(InspectionState now, ActionEntry action) {
    if (requestAllowed(now, action.actorSide(), action.createdAt())) {
      return now.withStatus(InspectionStatus.REQUESTED);
    }
    if (rerequestAllowed(now, action.actorSide())) {
      return now;
    }
    throw new BusinessException(ErrorCode.INVALID_STATE);
  }

  /**
   * 미확인 처리({@code MARK_UNCONFIRMED}, 서버, D 미확인 작업자가 남김): 점검 상태는 그대로다. 그 방향의 확인 기다림 항목이 상대 미확인이 되는
   * 것은 항목 규칙({@link InspectionItemTransitions})이 같은 행동으로 다시 계산하고, 그래서 잠기면 뒤따르는 {@code LOCK}이 상태를
   * 옮긴다(#392 Q1, #460). 행동 흐름에 넣는 것은 {@code LOCK}보다 앞선 원인이 재계산에 보이게 하려는 것이다(decisions 2026-11-28).
   *
   * <p>작성 중(상대가 더한 항목의 방향)·확인 요청·잠김(잠긴 뒤 더한 항목의 방향) 어느 때나 생길 수 있어 점검이 있기만 하면 받는다.
   */
  /**
   * 부위 사진 더하기(06 4-7 {@code part-photos}, 03 H "부위 사진"): 점검이 있는 동안 누구든(작성 중·확인 요청·잠김) 상태를 바꾸지 않고
   * 사진만 남긴다. 하자 주장이 아니라 확인 요청을 열지 않는다. 정산 완료·공유 중단은 pipeline이 먼저 막는다.
   */
  private static InspectionState addPartPhoto(InspectionState now) {
    if (!canAddPartPhoto(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    return now;
  }

  /**
   * 지금 부위 사진을 더할 수 있나(상세 조회의 {@code availableActions} {@code part-photos}, 06 4-0 "버튼과 실제 요청은 서버의
   * 같은 함수"). {@link #apply}의 부위 사진 더하기와 같은 판단이다: 있는 점검이면 상태와 상관없이 받는다. 호실 단위 거절(정산 완료·공유 중단 등)은 여기서
   * 보지 않는다({@code RoomGate.rejection}).
   */
  public static boolean canAddPartPhoto(InspectionState now) {
    return now.exists();
  }

  private static InspectionState markUnconfirmed(InspectionState now) {
    if (!now.exists()) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    return now;
  }

  /**
   * 서버 잠금({@code LOCK}, 03 H "잠기는 조건"): 확인 요청 → 잠김. 잠글지는 항목 응답을 남기는 {@code save}가 {@link
   * InspectionLock}으로 정하고 딸린 서버 행동으로 남긴다. 여기서는 그 기록을 다시 계산할 때({@code Replay.fold}) 상태만 옮긴다. 확인 요청이
   * 아니면 {@code INVALID_STATE}다(잠금은 한 번만, 작성 중에는 잠기지 않음).
   */
  private static InspectionState lock(InspectionState now) {
    if (now.status() != InspectionStatus.REQUESTED) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    return now.withStatus(InspectionStatus.LOCKED);
  }

  /**
   * 이 측이 지금 [혼자 잠그기]를 누를 수 있나(상세 조회의 {@code availableActions}, 06 4-0). {@link #apply}의 혼자 잠그기와 같은
   * 판단이다. {@code state}는 혼자 진행 판단을 담은 지금 상태({@code InspectionStateStore.currentForLockAlone})여야 하고,
   * 판단을 담지 않았으면 거짓이다. 호실 단위 거절(정산 완료·공유 중단 등)은 여기서 보지 않는다({@code RoomGate.rejection}).
   */
  public boolean canLockAlone(InspectionState state, PartySide side) {
    return side != null && lockAloneState(state) && Boolean.TRUE.equals(state.canLockAlone());
  }

  /**
   * 혼자 잠그기(회원 {@code LOCK}, 06 4-7 {@code lock-alone}, 03 H "잠기는 조건", #392): 확인 요청 → 잠김. 확인 요청 중인
   * 점검만 되고(입주·퇴거 같은 규칙, 퇴거 점검은 거주 종료 뒤에도, #659), 아니면 {@code INVALID_STATE}다. 상대 사정으로 혼자 진행할 수 없거나 그
   * 점검에 상대가 요청한 기다리는 확인 요청이 남았으면 {@code SOLO_NOT_ALLOWED}다. 그 판단은 {@code
   * WaitService.canGoSolo}·{@code canGoSoloDirectly}의 결과({@code canLockAlone})를 그대로 쓰고 여기서 이유를 다시
   * 거르지 않는다(03 1-1 "함수 하나"). 재계산이라 모르면 그때 서버가 확인했다고 본다.
   */
  private static InspectionState lockAlone(InspectionState now) {
    if (!lockAloneState(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (now.lockAloneBlocked()) {
      throw new BusinessException(ErrorCode.SOLO_NOT_ALLOWED);
    }
    return now.withStatus(InspectionStatus.LOCKED);
  }

  /**
   * 이 측이 지금 [점검 마침]을 누를 수 있나(상세 조회의 {@code availableActions}, 06 4-0). {@link #apply}의 점검 마침과 같은
   * 판단이다. {@code state}는 거주 종료 뒤인지를 담은 지금 상태({@code InspectionStateStore.currentForFinish})여야 한다. 그
   * 뒤의 거주 종료·거주 종료 요청 규칙({@code RoomTransitions})과 호실 단위 거절은 여기서 보지 않는다.
   */
  public boolean canFinish(InspectionState state, PartySide side) {
    return finishAllowed(state, side);
  }

  /**
   * 퇴거 점검 마침({@code FINISH_INSPECTION}, 06 4-7 {@code finish}, 03 A "퇴거 점검 마침"·H "퇴거 점검"): 퇴거 점검의
   * 기준 측(작성자)만, 거주 중일 때만 누른다. 아니면 {@code INVALID_STATE}다. 점검 상태는 바꾸지 않는다: 점검은 거주 종료와 따로 잠겨(03 H) 작성
   * 중·확인 요청·잠김 어느 때나 누를 수 있고, 마친 뒤에도 상대는 잠기기 전까지 항목 확인·이견·추가를 한다. 거주 종료(세입자 측)와 거주 종료 요청(집주인 측)은 같은
   * 요청의 다음 단계가 남긴다({@code InspectionService.finish}).
   *
   * <p>재계산({@code Replay.fold})이면 거주 종료 뒤인지 몰라(null) 보지 않는다. 기록된 행동은 그때 서버가 이미 확인했다.
   */
  private static InspectionState finish(InspectionState now, ActionEntry action) {
    if (!finishAllowed(now, action.actorSide())) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    return now;
  }

  /** 점검 마침을 받을 수 있나: 있는 퇴거 점검이고, 누른 측이 기준 측이며, 거주 종료 뒤라고 확인되지 않았다. */
  private static boolean finishAllowed(InspectionState state, PartySide side) {
    return state.exists()
        && state.kind() == InspectionKind.MOVE_OUT
        && side != null
        && side == state.authorSide()
        && !Boolean.TRUE.equals(state.roomEnded());
  }

  /** 혼자 잠글 수 있는 점검 상태인가: 확인 요청 중인 점검(입주·퇴거). */
  private static boolean lockAloneState(InspectionState state) {
    return state.status() == InspectionStatus.REQUESTED;
  }

  /**
   * 점검 시작 뒤 {@code inspection.draft.stale-after}가 지났나(시작 + 기간이 된 때부터, 다른 7일 간격과 같은 이상 경계). 시작 시각을
   * 모르면 아니라고 본다: 시작·재계산 모두 {@code START_INSPECTION}이 채워 늘 있고, 모르는 채로 상대에게 열어 주는 것보다 막는 쪽이 안전하다.
   */
  private boolean draftIsStale(InspectionState state, Instant at) {
    Instant from = counterpartCanRequestAt(state);
    return from != null && !at.isBefore(from);
  }
}
