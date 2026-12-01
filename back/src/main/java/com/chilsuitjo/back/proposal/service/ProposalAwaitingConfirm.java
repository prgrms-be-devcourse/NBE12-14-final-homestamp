package com.chilsuitjo.back.proposal.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.MoneyAwaitingConfirm;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.entity.Proposal;
import com.chilsuitjo.back.proposal.repository.ProposalRepository;
import com.chilsuitjo.back.proposal.repository.ProposalStateStore;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import java.time.Instant;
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
 * {@link MoneyAwaitingConfirm}의 proposal 구현(#471). 상대가 연결하거나 다시 공유할 때 열 수리비 부담 제안 요청({@code
 * PROPOSAL})을 준다. 지금은 수리비 부담({@code REPAIR_BURDEN})만 본다(정산 항목·보증금 안건은 정산 쪽 확인 뒤).
 *
 * <p>주는 안건: head에 기다리는 안이 있고 그 안을 받는 측의 상대가 냈으며, 그 안건에 지금 열린 {@code PROPOSAL} 요청이 없는 것. 다시
 * 공유면({@code stoppedAt}) 그 시각 뒤에 만든 안만 준다(중단 동안 [바꾸기]·새 제안). 그 전에 만든 안은 이미 물었던 안이라 묻지 않는다(03 1-4
 * "닫힌 것 포함", 06 CONS-3j). 연결이면 기다리는 안 모두다(연결 전에는 요청을 열지 않음, {@code ProposalStateStore.canAsk}).
 */
@Service
@RequiredArgsConstructor
public class ProposalAwaitingConfirm implements MoneyAwaitingConfirm {

  private final ProposalRepository proposals;
  private final ProposalStateStore store;
  private final WaitQuery waits;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<MoneyAwaiting> of(UUID roomRecordId, PartySide recipientSide, Instant stoppedAt) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    PartySide requester =
        Objects.requireNonNull(recipientSide, "recipientSide") == PartySide.TENANT
            ? PartySide.LANDLORD
            : PartySide.TENANT;
    Set<AgendaRef> agendas = new LinkedHashSet<>();
    for (Proposal proposal : proposals.findByRoomRecordId(roomRecordId)) {
      if (proposal.agenda().kind() == AgendaKind.REPAIR_BURDEN) {
        agendas.add(proposal.agenda());
      }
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
      if (waiting.getProposedBySide() != requester
          || (stoppedAt != null && !waiting.getCreatedAt().isAfter(stoppedAt))) {
        continue;
      }
      RequestTarget target = RequestTarget.of(TargetKind.REPAIR_CASE, agenda.targetId());
      Optional<RequestView> latest = waits.latest(RequestKind.PROPOSAL, target);
      if (latest.isPresent() && latest.get().status().isOpen()) {
        continue;
      }
      result.add(new MoneyAwaiting(RequestKind.PROPOSAL, target, requester));
    }
    return List.copyOf(result);
  }
}
