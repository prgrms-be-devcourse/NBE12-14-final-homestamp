package com.chilsuitjo.back.correction.service;

import com.chilsuitjo.back.correction.entity.CorrectionRequest;
import com.chilsuitjo.back.correction.repository.CorrectionRequestRepository;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.CorrectionAwaitingConfirm;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.service.CorrectionsAwaitingConfirm;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link CorrectionsAwaitingConfirm}의 correction 구현(#314 선행 계약 2번, #569). 다시 공유할 때 고친 내용 확인 요청을 열
 * 기록을 <b>기록 상태로만</b> 골라 준다. 요청 이력과 호실 단계({@code canOpen})는 부르는 쪽이 본다. 그래서 응답 요청 표는 읽지 않는다.
 *
 * <ul>
 *   <li>대상: 기다리는({@code WAITING}) 고친 내용이 남은 기록. 고친 내용 확인 요청은 기록당 하나라(05 2-4, REP-7h) 고친 내용이 여럿이어도
 *       하나만 준다. 순서는 그 기록의 첫 기다리는 고친 내용을 만든 순서다
 *   <li>요청할 측: 고친 측({@code requested_by_side}). 한 기록은 원래 기록한 측만 고쳐 한 방향이다(05 2-4). 한 기록에 두 측이 섞여
 *       있으면 기록이 깨진 것이라 숨기지 않고 실패한다
 *   <li>마지막 시각({@code lastWaitingAt}): 그 기록의 기다리는 고친 내용 중 가장 늦게 만든 시각. 공유 중단으로 닫힌 요청 뒤에 새로 고친 것이
 *       있는지 부르는 쪽이 가를 때 쓴다(#651 D 리뷰)
 *   <li>빼는 것: 고친 측이나 상대의 공유 중단 제한이 살아 있을 때(불변식 18), 상대 자리가 탈퇴일 때. {@code
 *       JpaRepairsAwaitingConfirm}과 같은 기준이다. 다른 이유(처리 완료(양측)·정산 완료·상대 탈퇴)로는 고친 내용이 이미 {@code
 *       CLOSED}라 기다리는 것으로 오지 않는다
 * </ul>
 *
 * <p>호실 행을 잠근 저장 안에서만 불린다. 그래서 트랜잭션은 부르는 쪽 것에 참여하고, 없으면 거절한다. 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
@Service
@RequiredArgsConstructor
public class JpaCorrectionsAwaitingConfirm implements CorrectionsAwaitingConfirm {

  private final CorrectionRequestRepository corrections;
  private final CounterpartReader parties;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<CorrectionAwaitingConfirm> of(UUID roomRecordId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Map<RequestTarget, CorrectionAwaitingConfirm> byRecord = new LinkedHashMap<>();
    for (CorrectionRequest row :
        corrections.findByRoomRecordIdAndStatusOrderByCreatedAtAscIdAsc(
            roomRecordId, CorrectionStatus.WAITING)) {
      RequestTarget target = RequestTarget.of(row.targetKind().targetKind(), row.targetId());
      byRecord.merge(
          target,
          new CorrectionAwaitingConfirm(target, row.getRequestedBySide(), row.getCreatedAt()),
          JpaCorrectionsAwaitingConfirm::later);
    }
    Map<PartySide, Boolean> reachable = new EnumMap<>(PartySide.class);
    return byRecord.values().stream()
        .filter(c -> reachable.computeIfAbsent(c.baseSide(), side -> reachable(roomRecordId, side)))
        .toList();
  }

  /** 같은 기록의 두 줄을 하나로: 측은 같아야 하고, 시각은 늦은 쪽. */
  private static CorrectionAwaitingConfirm later(
      CorrectionAwaitingConfirm earlier, CorrectionAwaitingConfirm next) {
    if (earlier.baseSide() != next.baseSide()) {
      throw new IllegalStateException("한 기록을 두 측이 고쳤어요: " + earlier.target());
    }
    return next.lastWaitingAt().isAfter(earlier.lastWaitingAt()) ? next : earlier;
  }

  /** 이 측이 상대에게 물을 수 있나: 상대 자리가 탈퇴가 아니고, 두 측 모두 공유 중단 제한이 없다. */
  private boolean reachable(UUID roomRecordId, PartySide side) {
    RoomParties room = parties.read(roomRecordId, side);
    return !room.counterpart().withdrawn()
        && !room.mySharingStoppedApplies()
        && !room.counterpartSharingStoppedApplies();
  }
}
