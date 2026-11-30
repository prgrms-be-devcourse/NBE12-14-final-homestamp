package com.chilsuitjo.back.proposal.dto;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 제안 하나의 줄까지 담은 모습(읽기 전용, {@code ProposalService.views}). 수리 건 상세가 합의한 안·기다리는 안·마지막 안을 보일 때 쓴다(06
 * 4-6 {@code money}).
 *
 * @param id 제안 ID
 * @param proposedBy 제안한 측
 * @param round 회차
 * @param lines 줄(만든 순서). 비용 없음이면 빈 목록
 * @param noCost 비용 없음 안인지
 * @param createdAt 제안한 시각
 */
public record ProposalView(
    UUID id,
    PartySide proposedBy,
    int round,
    List<MoneyLine> lines,
    boolean noCost,
    Instant createdAt) {

  public ProposalView {
    lines = List.copyOf(lines);
  }
}
