package com.chilsuitjo.back.proposal.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 수리 건 상세에 넣을 부담안과 지금 누를 수 있는 행동. */
public record RepairBurdenDetail(
    AgendaStatus status,
    ProposalCard waiting,
    ProposalCard agreed,
    ProposalCard previousAgreed,
    Dispute dispute,
    List<String> availableActions) {

  /** 부담안 한 건. 실제 요청에 화면에서 본 제안 ID를 보낼 때 {@code id}를 쓴다. */
  public record ProposalCard(
      UUID id,
      PartySide proposedBy,
      List<MoneyLine> lines,
      boolean noCost,
      int round,
      Instant createdAt) {}

  /** 현재 화면에 함께 표시할 이견. 사유와 시각은 응답 행동에서 읽는다. */
  public record Dispute(ProposalCard proposal, String reason, Instant at) {}
}
