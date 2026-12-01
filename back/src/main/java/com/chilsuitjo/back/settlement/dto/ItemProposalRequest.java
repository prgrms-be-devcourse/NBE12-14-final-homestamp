package com.chilsuitjo.back.settlement.dto;

import com.chilsuitjo.back.proposal.rule.LineKind;
import java.util.UUID;

/**
 * 기존 정산 항목에 내는 금액안(06 4-8 {@code POST /api/settlement-items/{id}/proposals}). 금액·방향·사유가 한 제안이다(03
 * I).
 *
 * @param direction {@code DEDUCT}·{@code ADD}
 * @param amount 금액(원). 0 이상
 * @param reason 새 금액안의 사유(꼭 있음)
 * @param seenProposalId 화면이 본 답 기다리는 안. 내가 낸 안을 답 전에 바꾸면 그 안, 기다리는 안이 없었으면 null
 * @param disputeReason 상대 안에 대한 이견 사유. 역제안에 필수
 */
public record ItemProposalRequest(
    LineKind direction, Long amount, String reason, UUID seenProposalId, String disputeReason) {}
