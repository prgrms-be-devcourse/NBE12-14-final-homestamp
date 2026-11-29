package com.chilsuitjo.back.settlement.dto;

/**
 * 보증금 금액 적기(06 4-8 {@code POST /api/settlements/{id}/deposit-proposals}, SET-1).
 *
 * @param amount 보증금 금액(원). 1 이상
 */
public record DepositRequest(Long amount) {}
