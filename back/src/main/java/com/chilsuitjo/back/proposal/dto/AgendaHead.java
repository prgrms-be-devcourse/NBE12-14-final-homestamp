package com.chilsuitjo.back.proposal.dto;

import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import java.util.UUID;

/**
 * 보는 사람에게 보이는 행동만으로 다시 쌓은 안건 head(읽기 전용, {@code ProposalService.headAsSeen}). 상태와 안들이 같은 시점을
 * 가리킨다(06 4-6 수리 건 상세 {@code money}).
 *
 * @param status 안건 상태. 보이는 제안 행동이 없으면 {@code NONE}
 * @param currentProposalId 답 기다리는 안. 없으면 null
 * @param agreedProposalId 합의한 안. 없으면 null
 * @param previousAgreedProposalId 바탕 금액이 바뀌어 마지막으로 풀린 합의(03 1-2 "이전 합의를 참고로"). 지금 합의가 있거나 풀린 합의가
 *     없으면 null
 */
public record AgendaHead(
    AgendaStatus status,
    UUID currentProposalId,
    UUID agreedProposalId,
    UUID previousAgreedProposalId) {}
