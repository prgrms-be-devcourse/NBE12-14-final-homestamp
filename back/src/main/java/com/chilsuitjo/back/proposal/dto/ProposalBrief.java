package com.chilsuitjo.back.proposal.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.proposal.rule.LineKind;
import java.time.Instant;
import java.util.UUID;

/**
 * 제안 하나의 요약(읽기 전용, {@code ProposalService.brief}). 안건 주인이 head가 가리키는 안의 금액·낸 측을 화면에 보일 때 쓴다.
 *
 * @param id 제안 ID
 * @param proposedBy 제안한 측
 * @param total 줄 금액의 합. 비용 없음·빼기 안이면 0
 * @param createdAt 제안한 시각
 * @param lineKind 줄이 하나뿐인 안(보증금 {@code DEPOSIT}, 정산 항목 {@code DEDUCT}·{@code ADD})의 줄 종류. 줄이 없거나
 *     여럿이면 null
 * @param exclude 정산 항목 빼기 안인지
 * @param reason 정산 항목 안의 사유. 그 밖에는 null
 * @param disputeReason 역제안이면 상대 안에 남긴 이견 사유({@code COUNTER} 행동의 {@code reason}, 06 MONEY-4a). 역제안이
 *     아니면 null
 */
public record ProposalBrief(
    UUID id,
    PartySide proposedBy,
    long total,
    Instant createdAt,
    LineKind lineKind,
    boolean exclude,
    String reason,
    String disputeReason) {}
