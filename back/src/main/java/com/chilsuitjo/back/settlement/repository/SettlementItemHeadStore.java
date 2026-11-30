package com.chilsuitjo.back.settlement.repository;

import static com.chilsuitjo.back.global.error.ErrorCode.NOT_FOUND;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.rule.AgendaState;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.service.AgendaHeadStore;
import com.chilsuitjo.back.settlement.entity.SettlementItem;
import com.chilsuitjo.back.settlement.rule.SettlementItemStatus;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 정산 항목 안건의 head({@code settlement_item}의 {@code status}·{@code current_proposal_id}·{@code
 * agreed_proposal_id})를 읽고 쓴다({@code AgendaHeadStore}, decisions 2026-11-24). 규칙은 검사하지 않는다(규칙은
 * {@code ProposalTransitions}에만).
 *
 * <p>정산 항목에는 나눌 바탕 금액이 없어 기준 금액은 늘 {@code null}이다. 항목은 첫 제안과 함께 생겨 "미정"이 없다(V1 {@code status}
 * CHECK). 미정으로 가는 길은 합의 없는 안을 거두는 것뿐인데, 정산 항목에서는 {@code ProposalTransitions}가 막는다(decisions
 * 2026-11-30). 그래서 {@code NONE}이 오면 버그로 보고 거절한다. 상태·합의가 바뀌거나 새 안이 생기면 {@link
 * SettlementChanges#changed}를 부른다({@code DepositAgendaHeadStore}와 같음).
 */
@Component
@RequiredArgsConstructor
public class SettlementItemHeadStore implements AgendaHeadStore {

  private final SettlementItemRepository items;
  private final SettlementChanges changes;

  @Override
  public AgendaKind kind() {
    return AgendaKind.SETTLEMENT_ITEM;
  }

  @Override
  public AgendaState load(UUID roomRecordId, UUID targetId) {
    SettlementItem row =
        items
            .findById(targetId)
            .filter(i -> i.getRoomRecordId().equals(roomRecordId))
            .orElseThrow(() -> new BusinessException(NOT_FOUND));
    return new AgendaState(
        roomRecordId,
        new AgendaRef(AgendaKind.SETTLEMENT_ITEM, targetId),
        toAgendaStatus(row),
        row.getCurrentProposalId(),
        row.getAgreedProposalId(),
        null);
  }

  /** {@inheritDoc} 같은 트랜잭션에서 {@link #load}가 읽은 행이라 1차 캐시에서 꺼낸다. */
  @Override
  public void save(AgendaState next) {
    if (next.agenda().kind() != AgendaKind.SETTLEMENT_ITEM) {
      throw new IllegalArgumentException("정산 항목 안건이 아니에요: " + next.agenda());
    }
    UUID itemId = next.agenda().targetId();
    SettlementItem row =
        items
            .findById(itemId)
            .filter(i -> i.getRoomRecordId().equals(next.roomRecordId()))
            .orElseThrow(() ->
                new IllegalStateException(
                    "이 호실의 정산 항목이 아니에요: " + next.roomRecordId() + "/" + itemId));
    SettlementItemStatus status = toItemStatus(next.status());
    boolean changed =
        row.getStatus() != status
            || !Objects.equals(row.getAgreedProposalId(), next.agreedProposalId())
            // 기다리는 안이 비는 것(거둠·정산 완료의 closeAllInRoom)은 세지 않는다. 정산 완료도 기다리는 안을 비우므로,
            // 끝내기를 확인한 사람이 본 결과와 같다. closeAllInRoom까지 세면 끝내는 중에 번호가 오르고 끝내기 요청이 닫힌다
            || (next.currentProposalId() != null
                && !next.currentProposalId().equals(row.getCurrentProposalId()));
    row.moveHead(status, next.currentProposalId(), next.agreedProposalId());
    if (changed) {
      changes.changed(row.getSettlementId());
    }
  }

  /** 항목 행 → {@code AgendaStatus}. */
  static AgendaStatus toAgendaStatus(SettlementItem row) {
    return switch (row.getStatus()) {
      case PENDING -> AgendaStatus.PENDING;
      case AGREED -> AgendaStatus.AGREED;
      case DISPUTE -> AgendaStatus.DISPUTE;
      case EXCLUDED -> AgendaStatus.EXCLUDED;
    };
  }

  /** {@code AgendaStatus} → 항목 상태. 정산 항목에는 미정·비용 없음이 없다. */
  static SettlementItemStatus toItemStatus(AgendaStatus status) {
    return switch (status) {
      case PENDING -> SettlementItemStatus.PENDING;
      case AGREED -> SettlementItemStatus.AGREED;
      case DISPUTE -> SettlementItemStatus.DISPUTE;
      case EXCLUDED -> SettlementItemStatus.EXCLUDED;
      case NONE, NO_COST -> throw new IllegalArgumentException("정산 항목에는 " + status + " 상태가 없어요");
    };
  }
}
