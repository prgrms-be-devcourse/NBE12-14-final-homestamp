package com.chilsuitjo.back.proposal.dto;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.UUID;

/**
 * 제안 하나의 요약(읽기 전용, {@code ProposalService.brief}). 안건 주인이 head가 가리키는 안의 금액·낸 측을 화면에 보일 때 쓴다.
 *
 * @param id 제안 ID
 * @param proposedBy 제안한 측
 * @param total 줄 금액의 합. 비용 없음 안이면 0
 * @param createdAt 제안한 시각
 */
public record ProposalBrief(UUID id, PartySide proposedBy, long total, Instant createdAt) {}
