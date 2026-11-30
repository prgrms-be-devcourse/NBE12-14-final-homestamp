package com.chilsuitjo.back.settlement.dto;

import java.util.UUID;

/**
 * 보증금 금액 적기(06 4-8 {@code POST /api/settlements/{id}/deposit-proposals}, SET-1).
 *
 * @param amount 보증금 금액(원). 1 이상
 * @param seenProposalId 화면이 본 답 기다리는 보증금 안(조회의 {@code deposit.waiting.proposalId}). 내가 적은 금액을 답 전에
 *     바꾸면 그 안([바꾸기], MONEY-3f와 같음), 기다리는 금액이 없었으면 null
 */
public record DepositRequest(Long amount, UUID seenProposalId) {}
