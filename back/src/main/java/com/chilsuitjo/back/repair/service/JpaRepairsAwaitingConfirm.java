package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.RepairAwaitingConfirm;
import com.chilsuitjo.back.notification.dto.RepairAwaitingReshare;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.RepairsAwaitingConfirm;
import com.chilsuitjo.back.notification.service.RepairsAwaitingReshare;
import com.chilsuitjo.back.repair.entity.RepairCase;
import com.chilsuitjo.back.repair.repository.RepairCaseRepository;
import com.chilsuitjo.back.repair.rule.ClosedBy;
import com.chilsuitjo.back.repair.rule.RepairStatus;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link RepairsAwaitingConfirm}(초대, #562, #370 SV-05 B 답)과 {@link RepairsAwaitingReshare}(다시 공유,
 * #700, #314 선행 계약 2번)의 repair 구현. 확인 요청을 열 수리 건을 <b>기록 상태로만</b> 골라 준다. 요청 이력(한 번이라도 물었나)과 호실
 * 단계({@code canOpen})는 부르는 쪽({@code InviteRequestLinker}, 다시 공유는 notification의 메서드)이 자리마다 본다(#558 B
 * 리뷰 2번). 그래서 응답 요청 표는 읽지 않는다. 건마다 하나만 준다.
 *
 * <ul>
 *   <li>하자 확인({@code DEFECT_CONFIRM}): 시작 전·처리 중이고 하자 인정에 아직 답이 없는 건({@code PENDING}·{@code
 *       UNCONFIRMED}). 요청하는 측은 등록한 측이다({@code RepairStateStore.openDefectRequest}와 같음). 다시 공유 때 사실
 *       시각은 등록한 시각
 *   <li>종료 확인({@code CLOSE_CONFIRM}), 종료 확인 대기({@code CLOSE_WAIT}) 건: 요청하는 측은 종료를 요청한 측(마지막 {@code
 *       REQUEST_CLOSE}, {@code RepairStateStore.closeRequestedBy}와 같음). 상대가 공유를 그만둔 동안 낸 종료 요청은 요청
 *       없이 남으므로(#314 B 답 2번 (iii)) 다시 공유할 때 연다. 다시 공유 때 사실 시각은 그 종료 요청 시각이다. 하자 인정에 답이 없어도 하자 확인은
 *       주지 않는다: 종료까지 간 건에서 하자 확인이 열어 줄 "혼자 수리 진행"은 이미 지났고, 하자 응답은 요청 없이 늦게 할 수 있다(처리 완료 건과 같은 이유)
 *   <li>종료 확인, 처리 완료 건(초대 때만): 한쪽이 혼자 끝낸 건({@code closed_by} = {@code TENANT}·{@code LANDLORD})
 *       하나만. 하자 확인은 혼자 수리 진행을 여는 요청이라 끝난 건에 열어도 여는 것이 없다(SV-05). 요청하는 측은 끝낸 측이다. 혼자 끝내기는 물을 상대가
 *       처음부터 없을 때만 되므로(03 1-1) 공유 중단 동안 생기지 않아 다시 공유 때는 주지 않는다
 *   <li>빼는 것: 요청하는 측이나 상대의 공유 중단 제한이 살아 있을 때({@code defectRequestReachable}와 같은 기준, 불변식 18), 상대 자리가
 *       탈퇴일 때. 탈퇴한 자리는 다시 초대할 수 없어(room {@code Party.invite}·{@code reinvite}) 실제로는 오지 않지만, 상대 탈퇴로
 *       혼자 끝낸 건을 기록 상태로는 가를 수 없어 막아 둔다(1-1 "탈퇴: 돌아오지 않는다")
 * </ul>
 *
 * <p>호실 행을 잠근 저장 안에서만 불린다. 그래서 트랜잭션은 부르는 쪽 것에 참여하고, 없으면 거절한다. 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
@Service
@RequiredArgsConstructor
public class JpaRepairsAwaitingConfirm implements RepairsAwaitingConfirm, RepairsAwaitingReshare {

  private static final Set<AckState> UNANSWERED = Set.of(AckState.PENDING, AckState.UNCONFIRMED);

  private final RepairCaseRepository cases;
  private final CounterpartReader parties;
  private final ActionReader actions;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<RepairAwaitingConfirm> of(UUID roomRecordId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    List<RepairCase> rows = cases.findByRoomRecordIdOrderByCreatedAtAscIdAsc(roomRecordId);
    Map<UUID, ActionEntry> closeRequests = closeRequests(roomRecordId, rows);
    Map<PartySide, Boolean> reachable = new EnumMap<>(PartySide.class);
    return rows.stream()
        .map(row -> awaiting(row, sideOf(closeRequests.get(row.getId()))))
        .flatMap(Optional::stream)
        .filter(c -> reachable.computeIfAbsent(c.baseSide(), side -> reachable(roomRecordId, side)))
        .toList();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<RepairAwaitingReshare> ofResharing(UUID roomRecordId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    List<RepairCase> rows = cases.findByRoomRecordIdOrderByCreatedAtAscIdAsc(roomRecordId);
    Map<UUID, ActionEntry> closeRequests = closeRequests(roomRecordId, rows);
    Map<PartySide, Boolean> reachable = new EnumMap<>(PartySide.class);
    return rows.stream()
        .map(row -> resharing(row, closeRequests.get(row.getId())))
        .flatMap(Optional::stream)
        .filter(c -> reachable.computeIfAbsent(c.baseSide(), side -> reachable(roomRecordId, side)))
        .toList();
  }

  /**
   * 기록 상태로 본 확인 요청 하나. 열 것이 없으면 빈 값.
   *
   * @param closeRequestedBy 종료 확인 대기면 종료를 요청한 측, 아니면 null
   */
  static Optional<RepairAwaitingConfirm> awaiting(RepairCase row, PartySide closeRequestedBy) {
    return switch (row.getStatus()) {
      case NOT_STARTED, IN_PROGRESS ->
          UNANSWERED.contains(row.getDefectAck())
              ? Optional.of(
                  new RepairAwaitingConfirm(
                      row.getId(), RequestKind.DEFECT_CONFIRM, row.getCreatedBySide()))
              : Optional.empty();
      case CLOSE_WAIT -> {
        if (closeRequestedBy == null) {
          // 종료 확인 대기는 REQUEST_CLOSE로만 된다(RepairTransitions). 없으면 기록이 깨진 것이라 숨기지 않는다
          throw new IllegalStateException("종료를 요청한 행동이 없어요: " + row.getId());
        }
        yield Optional.of(
            new RepairAwaitingConfirm(row.getId(), RequestKind.CLOSE_CONFIRM, closeRequestedBy));
      }
      case DONE -> {
        ClosedBy closedBy = row.getClosedBy();
        yield closedBy == ClosedBy.TENANT || closedBy == ClosedBy.LANDLORD
            ? Optional.of(
                new RepairAwaitingConfirm(
                    row.getId(), RequestKind.CLOSE_CONFIRM, PartySide.valueOf(closedBy.name())))
            : Optional.empty();
      }
    };
  }

  /**
   * 다시 공유 때 기록 상태로 본 확인 요청 하나. 초대 때({@link #awaiting})와 같은 건·종류에서 처리 완료 건만 빼고, 사실 시각을 붙인다.
   *
   * @param closeRequest 종료 확인 대기면 마지막 종료 요청 행동, 아니면 null
   */
  static Optional<RepairAwaitingReshare> resharing(RepairCase row, ActionEntry closeRequest) {
    if (row.getStatus() == RepairStatus.DONE) {
      return Optional.empty();
    }
    return awaiting(row, sideOf(closeRequest))
        .map(c ->
            new RepairAwaitingReshare(
                c.repairCaseId(),
                c.kind(),
                c.baseSide(),
                c.kind() == RequestKind.CLOSE_CONFIRM
                    ? closeRequest.createdAt()
                    : row.getCreatedAt()));
  }

  private static PartySide sideOf(ActionEntry closeRequest) {
    return closeRequest == null ? null : closeRequest.actorSide();
  }

  /**
   * 종료 확인 대기 건마다 마지막 종료 요청 행동({@code REQUEST_CLOSE}, 행동은 {@code room_seq} 순). 요청한 측과 시각을 함께 쓴다. 행동은
   * 그 건들 것만 한 번에 읽고, 대기 건이 없으면 읽지 않는다.
   */
  private Map<UUID, ActionEntry> closeRequests(UUID roomRecordId, List<RepairCase> rows) {
    List<ActionTarget> waiting =
        rows.stream()
            .filter(row -> row.getStatus() == RepairStatus.CLOSE_WAIT)
            .map(row -> ActionTarget.repairCase(row.getId()))
            .toList();
    if (waiting.isEmpty()) {
      return Map.of();
    }
    Map<UUID, ActionEntry> last = new HashMap<>();
    for (ActionEntry entry : actions.findByTargets(roomRecordId, waiting)) {
      if (entry.type() == ActionType.REQUEST_CLOSE && entry.target() != null) {
        last.put(entry.target().id(), entry);
      }
    }
    return last;
  }

  /** 이 측이 상대에게 물을 수 있나: 상대 자리가 탈퇴가 아니고, 두 측 모두 공유 중단 제한이 없다. */
  private boolean reachable(UUID roomRecordId, PartySide side) {
    RoomParties room = parties.read(roomRecordId, side);
    return !room.counterpart().withdrawn()
        && !room.mySharingStoppedApplies()
        && !room.counterpartSharingStoppedApplies();
  }
}
