package com.chilsuitjo.back.correction.service;

import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.correction.entity.CorrectionRequest;
import com.chilsuitjo.back.correction.repository.CorrectionRequestRepository;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.correction.rule.CorrectionTargetKind;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.notification.service.WaitService;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 다른 행동 때문에 한 기록의 기다리는 고친 내용을 답 없이 닫는다(05 2-5 {@code closed_reason}). 예: 처리 완료(양측 확인)가 되면 그 수리 건
 * 내용의 확인 전 고친 내용과 그 확인 요청을 {@code CLOSED_BY_BOTH}로 닫는다(06 REP-7l).
 *
 * <p>원인 행동의 {@code StateStore.save} 안에서 부른다. 그래서 pipeline이 연 트랜잭션과 호실 잠금 안에서 돌고, 닫힌 시각은 그 행동의 시각이다.
 * 고친 내용마다 행동을 따로 남기지 않는다(원인은 그 행동 기록).
 */
@Component
@RequiredArgsConstructor
public class CorrectionCloser {

  private final CorrectionRequestRepository corrections;
  private final WaitService waits;
  private final WaitQuery requests;
  private final ActionRequestContext requestContext;

  /**
   * 그 기록의 기다리는 고친 내용을 모두 닫고, 고친 내용 확인 요청({@code CORRECTION_CONFIRM}, 기록당 하나)도 같은 이유로 닫는다. 닫은 개수를
   * 돌려준다. 기다리는 것이 없어도 열린 확인 요청은 닫는다(이미 닫혔으면 아무것도 하지 않음).
   */
  public int closeWaiting(CorrectionTargetKind kind, UUID targetId, ClosedReason reason) {
    List<CorrectionRequest> waiting =
        corrections.findByTargetKeyAndStatus(kind.targetKey(targetId), CorrectionStatus.WAITING);
    waiting.forEach(row -> row.close(reason, requestContext.at()));
    waits.close(
        RequestTarget.of(kind.targetKind(), targetId), RequestKind.CORRECTION_CONFIRM, reason);
    return waiting.size();
  }

  /**
   * 호실의 확인 전 고친 내용(기다림·미확인)을 모두 닫는다(정산 완료 06 SET-5f, 초대 거절 #436). 고친 내용 확인 요청은 같은 트랜잭션의 {@code
   * WaitService.closeAll}(정산 완료)·{@code closeRequestedBy}(초대 거절)가 함께 닫는다. 닫은 개수를 돌려준다.
   */
  public int closeAllInRoom(UUID roomRecordId, ClosedReason reason) {
    return closeInRoom(
        roomRecordId, reason, EnumSet.of(CorrectionStatus.WAITING, CorrectionStatus.UNCONFIRMED));
  }

  /**
   * 공유 그만두기로 확인 요청이 닫힐 기록의 기다리는(WAITING) 고친 내용만 닫는다(03 G "공유 그만두기·탈퇴로 <b>응답 요청이 닫히면</b> 그 고친 내용도",
   * #370 Q4, #698 D 리뷰 6124485747 1번·B 답 7299894696). 기록마다 마지막 {@code CORRECTION_CONFIRM} 요청({@code
   * WaitQuery.latest}, 기록당 하나이고 요청한 측은 고친 측)을 보고, 그 요청이 기다림인 기록의 고친 내용만 닫는다. 이 범위는 같은 트랜잭션의 {@code
   * WaitService.closeAll(SHARING_STOPPED, …)}이 닫는 요청과 같다({@code CORRECTION_CONFIRM}은 기다림만).
   *
   * <ul>
   *   <li>남기는 것: 요청이 없는 기록(상대가 그만둔 동안 남겨 요청 없이 기다리는 고친 내용, decisions 2026-11-30 #569 ②)과 마지막 요청이 이미
   *       닫혔거나 미확인인 기록. 요청 없이 남은 것은 다시 공유할 때 {@code CorrectionsAwaitingConfirm}으로 요청이 열린다(03 6-6 8번
   *       "요청을 만들지 않았던 대상도 빠뜨리지 않는다"). 미확인 요청은 늦은 답으로 남으니(#370 Q4) 그 고친 내용도 남긴다
   *   <li>순서: {@code closeAll} <b>전에</b> 부른다. 뒤에 부르면 이번에 닫힌 요청과 원래 닫혀 있던 요청을 가르지 못한다
   * </ul>
   *
   * <p>닫은 개수를 돌려준다.
   */
  public int closeWaitingAskedInRoom(UUID roomRecordId, ClosedReason reason) {
    Map<RequestTarget, Boolean> asked = new HashMap<>();
    List<CorrectionRequest> closing =
        corrections
            .findByRoomRecordIdAndStatusIn(roomRecordId, EnumSet.of(CorrectionStatus.WAITING))
            .stream()
            .filter(row ->
                asked.computeIfAbsent(
                    RequestTarget.of(row.targetKind().targetKind(), row.targetId()),
                    this::waitingRequest))
            .toList();
    closing.forEach(row -> row.close(reason, requestContext.at()));
    return closing.size();
  }

  /** 이 기록의 마지막 고친 내용 확인 요청이 지금 기다림인가. */
  private boolean waitingRequest(RequestTarget target) {
    return requests
        .latest(RequestKind.CORRECTION_CONFIRM, target)
        .map(view -> view.status() == RequestStatus.WAITING)
        .orElse(false);
  }

  private int closeInRoom(
      UUID roomRecordId, ClosedReason reason, EnumSet<CorrectionStatus> statuses) {
    List<CorrectionRequest> open =
        corrections.findByRoomRecordIdAndStatusIn(roomRecordId, statuses);
    open.forEach(row -> row.close(reason, requestContext.at()));
    return open.size();
  }
}
