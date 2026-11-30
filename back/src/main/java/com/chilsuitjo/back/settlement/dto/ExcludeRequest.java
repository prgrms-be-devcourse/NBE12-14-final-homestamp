package com.chilsuitjo.back.settlement.dto;

import java.util.UUID;

/**
 * 정산 항목 빼기 제안(06 4-8 {@code POST /api/settlement-items/{id}/exclude}, SET-2b).
 *
 * @param reason 사유(꼭 있음)
 * @param seenProposalId 화면이 본 답 기다리는 안. 내가 낸 안을 답 전에 빼기로 바꾸면 그 안, 기다리는 안이 없었으면 null
 */
public record ExcludeRequest(String reason, UUID seenProposalId) {}
