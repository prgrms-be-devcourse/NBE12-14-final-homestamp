package com.chilsuitjo.back.proposal.service;

import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.MoneyAwaitingConfirm;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.entity.Proposal;
import com.chilsuitjo.back.proposal.repository.ProposalRepository;
import com.chilsuitjo.back.proposal.repository.ProposalStateStore;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link MoneyAwaitingConfirm}의 proposal 구현(#471). 상대가 연결하거나 다시 공유할 때 열 돈 안건의 제안 요청({@code
 * PROPOSAL})을 준다. 수리비 부담·정산 항목·보증금 안건 모두 같은 기준이다(#471 A 7299778721, #713 수리 건 출처 정산 항목에 서버가 붙인 안
 * 포함).
 *
 * <p>주는 안건: head에 기다리는 안이 있고 그 안을 받는 측의 상대가 냈으며, 그 안을 아직 묻지 않은 것. 판정은 요청 이력으로 한다(#471 A 7297501920
 * 2번, D 7298952277). 그 안건의 마지막 {@code PROPOSAL} 요청이 다음 중 하나면 이미 물었다고 보고 주지 않는다.
 *
 * <ul>
 *   <li>지금 열려 있다
 *   <li>그 안을 만든 뒤(같은 시각 포함)에 그 안을 낸 측이 열었다. 공유 중단으로 닫혔어도 되살리지 않는다(03 1-4 "닫힌 것 포함", 06 CONS-3j)
 *   <li>그 안을 낸 측의 요청이 그 안을 만든 뒤에 닫혔다. 연결된 동안 [바꾸기]는 새 요청 대신 {@code restart}로 같은 요청에 묶어 연 시각이 바뀌지 않기
 *       때문이다. 안을 만든 그 행동이 닫은 요청(새 안의 {@code AMOUNT_CHANGED}, 공유 중단 중 [바꾸기]의 {@code
 *       SHARING_STOPPED})은 닫힌 시각이 안과 같아 앞 안을 묻던 것으로 본다. 금액이 바뀌어 닫힌 것({@code AMOUNT_CHANGED})은 답할 안이
 *       달라졌다는 뜻이라 물은 것으로 치지 않는다
 * </ul>
 *
 * <p>그래서 연결 전·공유 중단 중에 낸 안, 중단 동안 [바꾸기]·새 제안·수리 건 금액 변경으로 붙은 안은 주고, 그만두기 전에 이미 물은 안은 주지 않는다. 연결 전에는
 * 요청을 열지 않으므로({@code ProposalStateStore.canAsk}) 연결이면 기다리는 안 모두가 된다. 그만둔 시각을 쓰지 않아 두 사람이 차례로 그만둔
 * 경우도 같은 판정이다. 정산 완료 뒤·공유 중단 제한처럼 지금 열 수 있는지는 부르는 쪽이 거른다.
 */
@Service
@RequiredArgsConstructor
public class ProposalAwaitingConfirm implements MoneyAwaitingConfirm {

  private final ProposalRepository proposals;
  private final ProposalStateStore store;
  private final WaitQuery waits;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<MoneyAwaiting> of(UUID roomRecordId, PartySide recipientSide) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    PartySide requester =
        Objects.requireNonNull(recipientSide, "recipientSide") == PartySide.TENANT
            ? PartySide.LANDLORD
            : PartySide.TENANT;
    Set<AgendaRef> agendas = new LinkedHashSet<>();
    for (Proposal proposal : proposals.findByRoomRecordId(roomRecordId)) {
      agendas.add(proposal.agenda());
    }
    List<MoneyAwaiting> result = new ArrayList<>();
    for (AgendaRef agenda : agendas) {
      UUID waitingId = store.readCurrent(roomRecordId, agenda).head().currentProposalId();
      if (waitingId == null) {
        continue;
      }
      Proposal waiting =
          proposals
              .findById(waitingId)
              .orElseThrow(() -> new IllegalStateException("기다리는 안이 없어요: " + waitingId));
      if (waiting.getProposedBySide() != requester) {
        continue;
      }
      RequestTarget target = ProposalStateStore.requestTarget(agenda);
      if (asked(waits.latest(RequestKind.PROPOSAL, target), waiting)) {
        continue;
      }
      result.add(new MoneyAwaiting(RequestKind.PROPOSAL, target, requester));
    }
    return List.copyOf(result);
  }

  /** 그 안을 이미 물었나(클래스 설명의 목록). 마지막 요청만 보면 된다: 같은 대상·종류의 기다림은 하나라 앞 요청은 마지막 요청이 열리기 전에 끝났다. */
  private static boolean asked(Optional<RequestView> latest, Proposal waiting) {
    if (latest.isEmpty()) {
      return false;
    }
    RequestView last = latest.get();
    if (last.status().isOpen()) {
      return true;
    }
    if (last.requestedBySide() != waiting.getProposedBySide()) {
      // 상대가 연 요청(역제안 전에 받은 요청 등)은 이 안을 물은 것이 아니다
      return false;
    }
    if (!last.openedAt().isBefore(waiting.getCreatedAt())) {
      return true;
    }
    return last.status() == RequestStatus.CLOSED
        && last.closedReason() != ClosedReason.AMOUNT_CHANGED
        && last.closedAt().isAfter(waiting.getCreatedAt());
  }
}
