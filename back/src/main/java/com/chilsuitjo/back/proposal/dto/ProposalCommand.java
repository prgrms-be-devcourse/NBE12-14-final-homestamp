package com.chilsuitjo.back.proposal.dto;

import java.util.List;
import java.util.UUID;

/**
 * 제안 서비스에 전달하는 금액 안과 사유.
 *
 * @param lines 제안하는 금액 줄
 * @param noCost 수리비를 비용 없음으로 제안하는지
 * @param exclude 정산 항목을 빼기로 제안하는지
 * @param reason 정산 항목 [바꾸기]·[빼기]의 사유(05 {@code proposal.reason}, 06 SET-2). 수리비 부담·보증금은 {@code
 *     null}. 이견·역제안 사유는 이 칸에 담지 않는다(행동 기록의 {@code reason}, decisions 2026-11-19)
 * @param seenProposalId 화면이 본 기다리는 안(06 4-6 {@code seenProposalId}). 없었으면 {@code null}. 잠근 뒤 지금
 *     기다리는 안과 다르면 {@code NOT_CURRENT_PROPOSAL}이고, 내 안이면 [바꾸기]다(decisions 2026-11-29)
 * @param disputeReason 상대 안에 대한 이견 사유. 역제안 행동에 남는다
 */
public record ProposalCommand(
    List<MoneyLine> lines,
    boolean noCost,
    boolean exclude,
    String reason,
    UUID seenProposalId,
    String disputeReason) {

  /** 역제안 사유 없이 내는 제안. */
  public ProposalCommand(
      List<MoneyLine> lines, boolean noCost, boolean exclude, String reason, UUID seenProposalId) {
    this(lines, noCost, exclude, reason, seenProposalId, null);
  }

  /** 본 안이 없는 제안(기다리는 안이 없던 화면). */
  public ProposalCommand(List<MoneyLine> lines, boolean noCost, boolean exclude, String reason) {
    this(lines, noCost, exclude, reason, null, null);
  }
}
