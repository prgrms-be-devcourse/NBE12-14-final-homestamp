package com.chilsuitjo.back.settlement.dto;

import com.chilsuitjo.back.proposal.rule.LineKind;

/**
 * 정산 항목 직접 입력(06 4-8 {@code POST /api/settlements/{id}/items}, SET-2).
 *
 * @param direction 보증금에서 빼면 {@code DEDUCT}, 더하면 {@code ADD}
 * @param category 종류(30자 이하, 예: "벽지 손상")
 * @param amount 금액(원). 1 이상
 * @param reason 사유(꼭 있음)
 */
public record ItemRequest(LineKind direction, String category, Long amount, String reason) {}
