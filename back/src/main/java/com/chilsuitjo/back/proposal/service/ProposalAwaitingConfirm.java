package com.chilsuitjo.back.proposal.service;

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
 * {@link MoneyAwaitingConfirm}의 proposal 구현(#471). 상대가 연결하거나 다시 공유할 때 열 제안 요청({@code PROPOSAL})을
 * 준다. 돈 안건 세 종류(수리비 부담·정산 항목·보증금)를 모두 본다.
 *
 * <p>주는 안건: head에 기다리는 안이 있고 그 안을 받는 측의 상대가 냈으며, 그 안을 아직 묻지 않은 것. 마지막 요청이 열려 있거나 제안 측이 안 생성 시각부터 연
 * 요청이면 이미 물은 안이다. 그 안을 만든 뒤 닫힌 요청({@code CLOSED})도 이미 물은 안으로 본다(03 1-4, 06 CONS-3j).
 *
 * <p>[바꾸기]는 같은 요청을 {@code restart}로 묶어 연 시각이 그대로라 닫힌 시각도 비교한다. 같은 행동에서 옛 요청을 닫고 새 안을 만들면 두 시각이 같아,
 * 새 안에는 옛 요청이 적용되지 않는다.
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

  // 역제안과 함께 끝난 상대 측 요청은 새 역제안에 대한 요청이 아니다.
  static boolean asked(Optional<RequestView> latest, Proposal waiting) {
    return latest
        .map(r ->
            r.status().isOpen()
                || (r.requestedBySide() == waiting.getProposedBySide()
                    && !r.openedAt().isBefore(waiting.getCreatedAt()))
                || (r.status() == RequestStatus.CLOSED
                    && r.closedAt().isAfter(waiting.getCreatedAt())))
        .orElse(false);
  }
}
