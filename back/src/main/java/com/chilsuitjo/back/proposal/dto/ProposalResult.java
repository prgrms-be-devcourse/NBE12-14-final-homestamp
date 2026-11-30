package com.chilsuitjo.back.proposal.dto;

import java.util.UUID;

/**
 * 제안 처리 결과. 멱등 재요청 여부를 함께 전달한다.
 *
 * @param proposalId 처리한 제안 ID
 * @param agenda 계약 호환을 위해 남긴 null 필드. 화면은 상세 조회로 안건을 다시 읽는다
 * @param replayed 같은 멱등 키의 기존 처리 결과를 돌려준 것인지
 */
public record ProposalResult(UUID proposalId, Void agenda, boolean replayed) {}
