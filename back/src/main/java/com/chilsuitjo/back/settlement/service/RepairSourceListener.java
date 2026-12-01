package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.rule.PaymentAmountConfirmed;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.ProposalBrief;
import com.chilsuitjo.back.proposal.dto.ProposalCommand;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.service.ProposalService;
import com.chilsuitjo.back.repair.rule.RepairAgreementChanged;
import com.chilsuitjo.back.repair.service.PaymentAmountConfirmedListener;
import com.chilsuitjo.back.repair.service.RepairListService;
import com.chilsuitjo.back.settlement.entity.SettlementItem;
import com.chilsuitjo.back.settlement.repository.SettlementItemRepository;
import com.chilsuitjo.back.settlement.rule.RepairCandidates;
import com.chilsuitjo.back.settlement.rule.SettlementItemSource;
import com.chilsuitjo.back.settlement.rule.SettlementItemStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 수리 건 금액이 바뀌면 그 수리 건에서 온 정산 항목을 다시 확인 대기로 돌린다(03 I "(자동) 수리 건 변경", 06 SET-2c). 수리 건 합의가 새로 정해지거나
 * 풀릴 때({@link RepairAgreementChanged}), 같이 확인한 지불이 바뀔 때({@link PaymentAmountConfirmed}) 그 수리 건의 후보를
 * 다시 세어 지금 항목의 안과 <b>다를 때만</b> 새 안을 붙인다({@code ProposalService.reproposeFromSource}).
 *
 * <ul>
 *   <li>새 후보가 금액이면 그 금액 안, 0원이 되면 빼기 안이다. 돈이 다시 정해지지 않았으면(미정·합의 대기·이견) 합의를 풀고 기다리던 안을 닫아 금액 미정인 확인
 *       대기로 둔다({@code ProposalService.releaseFromSource}): 물을 금액이 없다. 돈이 다시 정해지면 그 금액으로 묻는다
 *   <li>견주는 안은 기다리는 안, 없으면 합의한 안이다. 기다리는 안이 빼기 안이면 그대로 둔다(당사자가 빼자고 묻는 중)
 *   <li>새 안을 낸 측은 원인 행동을 한 측이다({@code ActionRequestContext.actorSide}). 서버 행동이 원인이면 그 항목을 넣은 측이다.
 *       기다리던 안이 같은 측의 금액 안이면 그 안을 바꾸는 것이라 문자는 다시 가지 않는다
 *   <li>값은 보는 사람으로 거르지 않은 지금 값이다({@code RepairListService.currentMoneyFacts}). 항목 안은 정산 조회가 공유를 그만둔
 *       시각 뒤 상대 안을 보이지 않으므로(보증금과 같은 기준), 공유를 그만둔 사람에게는 그 뒤 바뀐 금액이 보이지 않는다
 *   <li>제외된 항목, 직접 입력한 항목은 보지 않는다
 * </ul>
 *
 * <p>같은 트랜잭션의 동기 {@code @EventListener}다. 지불 확인 때는 repair의 {@code rebase}(풀린 합의)를 본 뒤에 돌도록 순서를
 * 늦춘다({@link #ORDER}). 같은 요청에서 두 이벤트가 함께 와도 두 번째는 이미 맞춘 안과 같아 아무것도 하지 않는다.
 */
@Component
@RequiredArgsConstructor
public class RepairSourceListener {

  /** 새 금액으로 다시 묻는 안의 사유(정산 항목 안은 사유가 꼭 있음). */
  static final String AMOUNT_CHANGED_REASON = "수리 건 금액이 바뀌었어요";

  /** 오갈 금액이 없어져 빼자고 묻는 안의 사유. */
  static final String NOTHING_LEFT_REASON = "수리 건에서 오갈 금액이 없어졌어요";

  /** repair {@code PaymentAmountConfirmedListener}(합의 풀기)보다 뒤. */
  static final int ORDER = PaymentAmountConfirmedListener.ORDER + 10;

  private final SettlementItemRepository items;
  private final RepairListService repairs;
  private final ProposalService proposals;
  private final ActionRequestContext requestContext;

  @Order(ORDER)
  @EventListener
  public void onPayment(PaymentAmountConfirmed event) {
    refresh(event.roomRecordId(), event.repairCaseId());
  }

  @Order(ORDER)
  @EventListener
  public void onAgreement(RepairAgreementChanged event) {
    refresh(event.roomRecordId(), event.repairCaseId());
  }

  private void refresh(UUID roomRecordId, UUID repairCaseId) {
    List<SettlementItem> rows =
        items
            .findByRoomRecordIdAndRepairCaseIdOrderByCreatedAtAscIdAsc(roomRecordId, repairCaseId)
            .stream()
            .filter(i -> i.getSource() == SettlementItemSource.REPAIR)
            .filter(i -> i.getStatus() != SettlementItemStatus.EXCLUDED)
            .toList();
    if (rows.isEmpty()) {
      return;
    }
    Optional<RepairCandidates.Candidate> candidate =
        repairs
            .currentMoneyFacts(roomRecordId, repairCaseId)
            .flatMap(facts -> RepairCandidates.of(MoneyLeftQuery.money(facts)));
    for (SettlementItem row : rows) {
      switch (candidate.orElse(null)) {
        case RepairCandidates.Amount amount -> refreshItem(row, amount.line());
        case RepairCandidates.Undecided undecided -> releaseItem(row);
        case null -> refreshItem(row, null);
      }
    }
  }

  /** 수리 건 돈이 다시 정해지지 않았다. 기다리는 안이 빼기 안이면 그대로 둔다. */
  private void releaseItem(SettlementItem row) {
    if (waitingIsExclude(row)) {
      return;
    }
    proposals.releaseFromSource(
        row.getRoomRecordId(), new AgendaRef(AgendaKind.SETTLEMENT_ITEM, row.getId()));
  }

  private boolean waitingIsExclude(SettlementItem row) {
    return row.getCurrentProposalId() != null
        && proposals
            .brief(row.getRoomRecordId(), row.getCurrentProposalId())
            .map(ProposalBrief::exclude)
            .orElse(false);
  }

  /**
   * @param line 새 후보 금액 줄. 0원이면 null(빼기 안)
   */
  private void refreshItem(SettlementItem row, MoneyLine line) {
    UUID room = row.getRoomRecordId();
    ProposalBrief compared = null;
    if (row.getCurrentProposalId() != null) {
      compared = proposals.brief(room, row.getCurrentProposalId()).orElse(null);
      if (compared != null && compared.exclude()) {
        return;
      }
    } else if (row.getAgreedProposalId() != null) {
      compared = proposals.brief(room, row.getAgreedProposalId()).orElse(null);
    }
    if (compared != null && same(compared, line)) {
      return;
    }
    AgendaRef agenda = new AgendaRef(AgendaKind.SETTLEMENT_ITEM, row.getId());
    PartySide side = requestContext.actorSide();
    if (side == null) {
      side = proposals.briefs(room, agenda).getFirst().proposedBy();
    }
    ProposalCommand cmd =
        line == null
            ? new ProposalCommand(List.of(), false, true, NOTHING_LEFT_REASON)
            : new ProposalCommand(List.of(line), false, false, AMOUNT_CHANGED_REASON);
    proposals.reproposeFromSource(room, agenda, side, cmd);
  }

  private static boolean same(ProposalBrief brief, MoneyLine line) {
    if (line == null) {
      return brief.exclude();
    }
    return !brief.exclude() && brief.lineKind() == line.kind() && brief.total() == line.amount();
  }
}
