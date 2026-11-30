package com.chilsuitjo.back.settlement.repository;

import static com.chilsuitjo.back.global.error.ErrorCode.NOT_FOUND;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.rule.AgendaState;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.service.AgendaHeadStore;
import com.chilsuitjo.back.settlement.entity.Settlement;
import com.chilsuitjo.back.settlement.rule.DepositStatus;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 보증금 안건의 head({@code settlement}의 {@code deposit_status}·{@code
 * current_deposit_proposal_id}·{@code agreed_deposit_proposal_id})를 읽고 쓴다({@code AgendaHeadStore},
 * decisions 2026-11-24). 규칙은 검사하지 않는다(규칙은 {@code ProposalTransitions}에만).
 *
 * <p>보증금은 나눌 바탕 금액이 없어 기준 금액({@code requiredTotal})은 늘 {@code null}이다(합계 검사 없음). 보증금이 새로 적히거나
 * 상태·합의가 바뀌면 정산이 바뀐 것이라 {@link SettlementChanges#changed}로 정산 모습 번호를 올리고 열린 끝내기 요청을 닫는다(06 SET-5b,
 * 불변식 19). 정산 완료 때 기다리는 안만 비우는 것({@code closeAllInRoom})은 정산 내용이 바뀐 것이 아니라 올리지 않는다.
 */
@Component
@RequiredArgsConstructor
public class DepositAgendaHeadStore implements AgendaHeadStore {

  private final SettlementRepository settlements;
  private final SettlementChanges changes;

  @Override
  public AgendaKind kind() {
    return AgendaKind.DEPOSIT;
  }

  @Override
  public AgendaState load(UUID roomRecordId, UUID targetId) {
    Settlement row =
        settlements
            .findById(targetId)
            .filter(s -> s.getRoomRecordId().equals(roomRecordId))
            .orElseThrow(() -> new BusinessException(NOT_FOUND));
    return new AgendaState(
        roomRecordId,
        new AgendaRef(AgendaKind.DEPOSIT, targetId),
        toAgendaStatus(row.getDepositStatus()),
        row.getCurrentDepositProposalId(),
        row.getAgreedDepositProposalId(),
        null);
  }

  /**
   * {@inheritDoc}
   *
   * <p>같은 트랜잭션에서 {@link #load}가 읽은 행이라 {@code findById}로 1차 캐시에서 꺼낸다. 관리 중인 엔티티라 commit 때 dirty
   * checking이 UPDATE를 보낸다.
   */
  @Override
  public void save(AgendaState next) {
    if (next.agenda().kind() != AgendaKind.DEPOSIT) {
      throw new IllegalArgumentException("보증금 안건이 아니에요: " + next.agenda());
    }
    UUID settlementId = next.agenda().targetId();
    Settlement row =
        settlements
            .findById(settlementId)
            .filter(s -> s.getRoomRecordId().equals(next.roomRecordId()))
            .orElseThrow(() ->
                new IllegalStateException(
                    "이 호실의 정산이 아니에요: " + next.roomRecordId() + "/" + settlementId));
    DepositStatus status = toDepositStatus(next.status());
    boolean changed =
        row.getDepositStatus() != status
            || !Objects.equals(row.getAgreedDepositProposalId(), next.agreedProposalId())
            || (next.currentProposalId() != null
                && !next.currentProposalId().equals(row.getCurrentDepositProposalId()));
    row.moveDepositHead(status, next.currentProposalId(), next.agreedProposalId());
    if (changed) {
      changes.changed(settlementId);
    }
  }

  /**
   * {@code DepositStatus} → {@code AgendaStatus}. 적기 전({@code NOT_ENTERED})은 제안이 없는 {@code NONE}이다.
   */
  static AgendaStatus toAgendaStatus(DepositStatus status) {
    return switch (status) {
      case NOT_ENTERED -> AgendaStatus.NONE;
      case PENDING -> AgendaStatus.PENDING;
      case AGREED -> AgendaStatus.AGREED;
      case DISPUTE -> AgendaStatus.DISPUTE;
    };
  }

  /** {@code AgendaStatus} → {@code DepositStatus}. 보증금에는 비용 없음·빼기가 없다. */
  static DepositStatus toDepositStatus(AgendaStatus status) {
    return switch (status) {
      case NONE -> DepositStatus.NOT_ENTERED;
      case PENDING -> DepositStatus.PENDING;
      case AGREED -> DepositStatus.AGREED;
      case DISPUTE -> DepositStatus.DISPUTE;
      case NO_COST, EXCLUDED -> throw new IllegalArgumentException("보증금에는 " + status + " 상태가 없어요");
    };
  }
}
