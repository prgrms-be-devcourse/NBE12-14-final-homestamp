package com.chilsuitjo.back.inspection.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.entity.InspectionItem;
import com.chilsuitjo.back.inspection.repository.InspectionItemRepository;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.repository.InspectionStateStore;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import com.chilsuitjo.back.inspection.rule.LockReason;
import com.chilsuitjo.back.notification.dto.AwaitingConfirm;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.notification.service.InspectionsAwaitingConfirm;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link InspectionsAwaitingConfirm}의 inspection 구현(#317, #399 {@code InviteRequestLinker}, #459).
 * 그 호실에서 확인 요청({@code REQUESTED}) 상태이거나 상대 없음으로 혼자 잠근({@code SOLO}) 점검 가운데 아직 답을 다 받지 않은 점검을 읽기만
 * 한다.
 *
 * <p>{@code baseSide}는 점검을 쓴 측({@code author_side})이다. 확인 요청 보내기는 상대 측이 "지금까지 쓴 것으로" 보내도 쓴 측을 기준
 * 측으로 응답 요청을 연다({@code InspectionStateStore} "Requesting", decisions 2026-11-25). 상대 측이 더한 항목의 확인
 * 요청(요청한 측 = 상대 측)은 여기서 주지 않는다: 초대받는 자리는 아직 연결 전이라 그 자리가 항목을 더했을 수 없다.
 *
 * <p>답을 받은 점검은 주지 않는다(포트 계약: 주면 닫힌 요청 대신 새 요청이 하나 더 열린다). 답을 받았는지는 inspection이 요청을 닫을 때와 같은 기준으로
 * 본다: 쓴 측 항목 가운데 미응답({@code PENDING}·{@code UNCONFIRMED})이 하나도 없으면 답함이다({@code
 * InspectionItemStateStore.answerIfSettled}). 쓴 측 항목이 없는 점검은 "하자 기록 없음" 확인(INSP-1c)을 기다리는 것이라 준다.
 * 확인 요청 상태면 그 확인을 받는 순간 잠겨 확인 요청 상태가 아니게 되고, 혼자 잠근 점검이면 상대 측의 {@code CONFIRM_ALL}이 남아 있으면 주지 않는다.
 * 작성 중인 점검과 항목 응답으로 잠긴 점검은 주지 않는다.
 *
 * <p><b>혼자 잠근 점검</b>(03 1-1 "상대가 나중에 오면", 03 H "잠긴 뒤", #392, #459). {@code lock_reason}이 {@code
 * SOLO}이고 혼자 잠그기 {@code LOCK}(회원 행동)의 payload {@code solo_reason}이 {@link #REOPENED_ON_INVITE}이면 확인
 * 요청 상태 점검과 같은 기준으로 준다. 받는 쪽은 잠긴 뒤에도 늦게 답하고(정산 완료 전까지), 잠금과 판은 그대로다. 탈퇴·공유 중단으로 혼자 잠근 점검은 열지
 * 않는다(탈퇴는 돌아오지 않는다). 혼자 잠그기 행동이 없는 {@code SOLO} 점검은 생길 수 없어(잠금과 행동을 한 트랜잭션에 남김) {@link
 * IllegalStateException}이다.
 *
 * <p>초대 {@code save}와 다시 공유 저장({@code ConnectionFollowUp.onResharing}, CONS-3m) 안(호실 행 잠금 뒤)에서만
 * 불린다. 다시 공유 때는 부르는 쪽이 그 방향에 요청이 한 번도 없었던 점검만 연다(상대가 공유를 그만둔 동안 보낸 [확인 요청], #471). 그래서 트랜잭션은 부르는 쪽
 * 것에 참여하고, 없으면 거절한다. 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
@Service
@RequiredArgsConstructor
public class JpaInspectionsAwaitingConfirm implements InspectionsAwaitingConfirm {

  private static final Set<AckState> UNANSWERED = Set.of(AckState.PENDING, AckState.UNCONFIRMED);

  /** 읽는 점검 상태. 잠긴 점검은 {@link #soloAwaitingAnswer}가 다시 거른다. */
  private static final List<InspectionStatus> READ =
      List.of(InspectionStatus.REQUESTED, InspectionStatus.LOCKED);

  /**
   * 상대가 초대되면 확인 요청을 다시 여는 혼자 진행 이유(#392, decisions 2026-11-28). 초대 거절({@code INVITE_REJECTED})은 D의
   * {@code SoloReason} 값이 들어온 뒤 더한다(#436, #459).
   */
  static final Set<SoloReason> REOPENED_ON_INVITE = EnumSet.of(SoloReason.NO_COUNTERPART);

  private final InspectionRepository inspections;
  private final InspectionItemRepository items;
  private final ActionReader actions;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<AwaitingConfirm> of(UUID roomRecordId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    return inspections.findByRoomRecordIdAndStatusInOrderByCreatedAtAsc(roomRecordId, READ).stream()
        .filter(row ->
            row.getStatus() == InspectionStatus.REQUESTED
                ? awaitingAnswer(row)
                : soloAwaitingAnswer(row))
        .map(row -> new AwaitingConfirm(row.getId(), row.getAuthorSide()))
        .toList();
  }

  /** 쓴 측 항목이 없거나, 쓴 측 항목 가운데 미응답이 남아 있다. */
  private boolean awaitingAnswer(Inspection row) {
    List<InspectionItem> authored = authored(row);
    return authored.isEmpty() || anyUnanswered(authored);
  }

  /**
   * 다시 여는 이유로 혼자 잠갔고, 쓴 측 항목 가운데 미응답이 남았거나 쓴 측 항목 없이 상대 측의 "하자 기록 없음" 확인이 아직 없다. 쓴 측 항목이 없을 때 상대 측의
   * {@code CONFIRM_ALL}은 그 확인뿐이다({@code InspectionItemStateStore.noItemsConfirmedBefore}와 같은 판단).
   */
  private boolean soloAwaitingAnswer(Inspection row) {
    if (row.getLockReason() != LockReason.SOLO) {
      return false;
    }
    List<ActionEntry> history = actions.findByTarget(ActionTarget.inspection(row.getId()));
    if (!reopenedOnInvite(row, history)) {
      return false;
    }
    List<InspectionItem> authored = authored(row);
    if (!authored.isEmpty()) {
      return anyUnanswered(authored);
    }
    return history.stream()
        .noneMatch(entry ->
            entry.type() == ActionType.CONFIRM_ALL
                && entry.actorSide() != null
                && entry.actorSide() != row.getAuthorSide());
  }

  /**
   * 혼자 잠그기 {@code LOCK}(회원 행동, 점검마다 하나)의 {@code solo_reason}이 다시 여는 이유인가. 값은 이름으로 비교한다(모르는 값이면 아님).
   */
  private static boolean reopenedOnInvite(Inspection row, List<ActionEntry> history) {
    ActionEntry lock =
        history.stream()
            .filter(entry -> entry.type() == ActionType.LOCK && entry.actorSide() != null)
            .findFirst()
            .orElseThrow(
                () -> new IllegalStateException("혼자 잠그기 행동이 없는 SOLO 점검이에요: " + row.getId()));
    Object reason = lock.payload().get(InspectionStateStore.SOLO_REASON);
    return REOPENED_ON_INVITE.stream().anyMatch(r -> r.name().equals(reason));
  }

  private List<InspectionItem> authored(Inspection row) {
    return items.findByInspectionIdOrderByIdAsc(row.getId()).stream()
        .filter(item -> item.getAddedBySide() == row.getAuthorSide())
        .toList();
  }

  private static boolean anyUnanswered(List<InspectionItem> authored) {
    return authored.stream().anyMatch(i -> UNANSWERED.contains(i.getStatus()));
  }
}
