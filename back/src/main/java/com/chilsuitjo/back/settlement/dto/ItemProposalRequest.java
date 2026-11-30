package com.chilsuitjo.back.settlement.dto;

import com.chilsuitjo.back.proposal.rule.LineKind;
import java.util.UUID;

/**
 * 정산 항목 [바꾸기](06 4-8 {@code POST /api/settlement-items/{id}/proposals}, SET-2d·2e). 금액·방향·사유가 한
 * 제안이다(03 I).
 *
 * @param direction {@code DEDUCT}·{@code ADD}
 * @param amount 금액(원). 1 이상
 * @param reason 사유(꼭 있음)
 * @param seenProposalId 화면이 본 답 기다리는 안. 내가 낸 안을 답 전에 바꾸면 그 안, 기다리는 안이 없었으면 null
 */
public record ItemProposalRequest(
    LineKind direction, Long amount, String reason, UUID seenProposalId) {}
