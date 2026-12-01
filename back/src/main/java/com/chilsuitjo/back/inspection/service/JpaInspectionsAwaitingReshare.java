package com.chilsuitjo.back.inspection.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.entity.InspectionItem;
import com.chilsuitjo.back.inspection.repository.InspectionItemRepository;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import com.chilsuitjo.back.notification.dto.InspectionAwaitingReshare;
import com.chilsuitjo.back.notification.dto.UnconfirmedPayload;
import com.chilsuitjo.back.notification.service.InspectionsAwaitingReshare;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link InspectionsAwaitingReshare}의 inspection 구현(#737). 그 호실의 점검마다, 항목을 더한 측별로 확인 기다림({@code
 * PENDING}) 항목이 있으면 그 방향을 준다. 읽기만 한다.
 *
 * <p>사실 시각은 항목마다 더한 시각({@code inspection_item.created_at})과 마지막 보충({@code SUPPLEMENT_ITEM} 행동, 행동
 * 기록이 원본) 중 늦은 것이고, 방향마다 그 가운데 가장 늦은 것을 준다. 보충은 항목을 확인 기다림으로 되돌리고 그 방향 요청을 다시 여는 사실이라(03 H "보충하면 다시
 * 열린다") 더한 것과 같이 본다. 잠긴 뒤에는 보충을 받지 않으므로(03 H "잠긴 뒤") 잠긴 점검의 보충 시각은 잠기기 전 것뿐이다.
 *
 * <p>작성 중 점검의 쓴 측 항목은 주지 않는다: 확인 요청을 보낼 때 함께 묻는다({@code InspectionItemStateStore} 항목 더하기와 같은 기준).
 * 상대 미확인({@code UNCONFIRMED}) 항목은 요청을 받았던 항목이라 사실 시각에 넣지 않는다.
 *
 * <p>쓴 측 항목 없이 확인 요청 상태인 점검은 "하자 기록 없음" 확인을 기다리는 쓴 측 방향으로 주고, 사실 시각은 마지막 [확인 요청]({@code
 * REQUEST_INSPECTION_CONFIRM}) 시각이다. 그래서 다시 공유 때 점검 방향은 이 포트 하나로 판정한다(#745 D 7303738566).
 *
 * <p>다시 공유 저장({@code ConnectionFollowUp.onResharing}, CONS-3m) 안(호실 행 잠금 뒤)에서만 불린다. 그래서 트랜잭션은 부르는 쪽
 * 것에 참여하고, 없으면 거절한다.
 */
@Service
@RequiredArgsConstructor
public class JpaInspectionsAwaitingReshare implements InspectionsAwaitingReshare {

  private static final List<InspectionStatus> ALL = List.of(InspectionStatus.values());

  private final InspectionRepository inspections;
  private final InspectionItemRepository items;
  private final ActionReader actions;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<InspectionAwaitingReshare> ofResharing(UUID roomRecordId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    List<InspectionAwaitingReshare> result = new ArrayList<>();
    for (Inspection row :
        inspections.findByRoomRecordIdAndStatusInOrderByCreatedAtAsc(roomRecordId, ALL)) {
      List<InspectionItem> all = items.findByInspectionIdOrderByIdAsc(row.getId());
      List<InspectionItem> waiting =
          all.stream()
              .filter(item -> item.getStatus() == AckState.PENDING)
              .filter(item -> !askedWithRequest(row, item))
              .toList();
      Map<PartySide, Instant> factAt = new EnumMap<>(PartySide.class);
      if (!waiting.isEmpty()) {
        Map<UUID, Instant> supplemented = lastSupplementAt(roomRecordId, waiting);
        for (InspectionItem item : waiting) {
          Instant at = latest(item.getCreatedAt(), supplemented.get(item.getId()));
          factAt.merge(item.getAddedBySide(), at, JpaInspectionsAwaitingReshare::latest);
        }
      }
      noItemsRequestedAt(row, all).ifPresent(at -> factAt.put(row.getAuthorSide(), at));
      factAt.forEach(
          (side, at) -> result.add(new InspectionAwaitingReshare(row.getId(), side, at)));
    }
    return result;
  }

  /**
   * 쓴 측 항목 없이 확인 요청 상태인 점검의 "하자 기록 없음" 확인(INSP-1c). 상대의 {@code CONFIRM_ALL}도, 쓴 측 방향의 미확인 처리도 아직
   * 없으면 마지막 [확인 요청] 시각을 사실 시각으로 준다({@code InspectionItemStateStore.awaitingAnswer}와 같은 기준). 상대가 공유를
   * 그만둔 동안 보낸 [확인 요청]은 점검만 확인 요청 상태로 바꾸고 요청을 열지 않는다.
   */
  private Optional<Instant> noItemsRequestedAt(Inspection row, List<InspectionItem> all) {
    PartySide author = row.getAuthorSide();
    if (row.getStatus() != InspectionStatus.REQUESTED
        || all.stream().anyMatch(item -> item.getAddedBySide() == author)) {
      return Optional.empty();
    }
    List<ActionEntry> history = actions.findByTarget(ActionTarget.inspection(row.getId()));
    if (history.stream().anyMatch(entry -> noItemsAnswered(entry, author))) {
      return Optional.empty();
    }
    return history.stream()
        .filter(entry -> entry.type() == ActionType.REQUEST_INSPECTION_CONFIRM)
        .map(ActionEntry::createdAt)
        .max(Instant::compareTo);
  }

  /** 쓴 측 방향의 답이 된 행동인가: 상대의 "하자 기록 없음" 확인, 또는 쓴 측이 요청한 방향의 미확인 처리. */
  private static boolean noItemsAnswered(ActionEntry entry, PartySide author) {
    if (entry.type() == ActionType.CONFIRM_ALL) {
      return entry.actorSide() != null && entry.actorSide() != author;
    }
    return entry.type() == ActionType.MARK_UNCONFIRMED
        && entry.payloadAs(UnconfirmedPayload.class).requestedBySide() == author;
  }

  /** 작성 중 점검의 쓴 측 항목은 확인 요청을 보낼 때 함께 묻는다(03 H). */
  private static boolean askedWithRequest(Inspection row, InspectionItem item) {
    return row.getStatus() == InspectionStatus.DRAFT
        && item.getAddedBySide() == row.getAuthorSide();
  }

  /** 항목마다 마지막 보충 시각. 보충이 없는 항목은 들지 않는다. */
  private Map<UUID, Instant> lastSupplementAt(UUID roomRecordId, List<InspectionItem> waiting) {
    List<ActionTarget> targets =
        waiting.stream()
            .map(item -> ActionTarget.of(TargetKind.INSPECTION_ITEM, item.getId()))
            .toList();
    Map<UUID, Instant> last = new HashMap<>();
    for (ActionEntry entry : actions.findByTargets(roomRecordId, targets)) {
      if (entry.type() == ActionType.SUPPLEMENT_ITEM) {
        last.merge(entry.target().id(), entry.createdAt(), JpaInspectionsAwaitingReshare::latest);
      }
    }
    return last;
  }

  private static Instant latest(Instant a, Instant b) {
    if (b == null) {
      return a;
    }
    return a.isAfter(b) ? a : b;
  }
}
