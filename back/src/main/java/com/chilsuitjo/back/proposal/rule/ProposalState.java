package com.chilsuitjo.back.proposal.rule;

import com.chilsuitjo.back.global.common.PartySide;
import java.util.UUID;

/**
 * 돈 안건 규칙({@code ProposalTransitions.apply}·{@code rebase})이 보는 지금 상태. {@code
 * ProposalStateStore.load}가 호실을 잠근 뒤에 만든다.
 *
 * <p>행동에서 오는 값(누가·어느 제안에·언제·사유)은 {@code ActionEntry}에 있어서 여기에 두지 않는다. 다만 제안·역제안은 아직 저장되지 않은 안이라
 * {@code load}가 DB에서 읽을 수 없어서, 규칙이 볼 요약({@link Draft})을 요청에서 받아 여기에 둔다. 금액 줄은 행동 payload에 넣지 않는다(05
 * 2-3 "작은 부가 값만", 원본은 {@code proposal_line} 하나).
 *
 * @param head 안건 head(상태·기다리는 안·합의한 안·기준 금액). {@code AgendaHeadStore.load}가 읽은 그대로다
 * @param waiting {@code head.currentProposalId()}가 가리키는 기다리는 안의 요약. 기다리는 안이 없으면 null
 * @param draft 지금 내는 제안의 요약. 제안이 아닌 행동(동의·이견·철회)과 같은 키로 다시 온 제안이면 null
 * @param agreed {@code head.agreedProposalId()}가 가리키는 합의한 안의 요약. 바탕 금액이 바뀔 때({@code
 *     ProposalStateStore.loadForRebase})만 채운다. 그 밖의 읽기에서는 합의가 있어도 null이다(행동 규칙은 합의한 안의 금액을 보지 않음)
 */
public record ProposalState(AgendaState head, Waiting waiting, Draft draft, Agreed agreed) {

  /** 제안을 내지 않는 행동(동의·이견·철회)의 상태. */
  public ProposalState(AgendaState head, Waiting waiting) {
    this(head, waiting, null, null);
  }

  /** 제안하는 중인 상태. */
  public ProposalState(AgendaState head, Waiting waiting, Draft draft) {
    this(head, waiting, draft, null);
  }

  /**
   * 기다리는 안의 요약.
   *
   * @param id 제안 ID({@code head.currentProposalId()}와 같다)
   * @param proposedBy 낸 측
   * @param total 줄 금액의 합. {@code proposal}에는 합계 칸이 없어서 {@code load}가 {@code proposal_line}을 더해 채운다
   * @param noCost 비용 없음 안인지
   * @param exclude 정산 항목 빼기 안인지(동의하면 제외됨, 03 I)
   */
  public record Waiting(
      UUID id, PartySide proposedBy, long total, boolean noCost, boolean exclude) {

    /** 빼기가 아닌 안(수리비 부담·보증금, 정산 항목 금액). */
    public Waiting(UUID id, PartySide proposedBy, long total, boolean noCost) {
      this(id, proposedBy, total, noCost, false);
    }
  }

  /**
   * 합의한 안의 요약. 바탕 금액이 바뀔 때 합의를 풀지 보려고 읽는다(03 1-2 "합의가 풀리는 유일한 경우").
   *
   * @param id 제안 ID({@code head.agreedProposalId()}와 같다)
   * @param total 줄 금액의 합
   * @param noCost 비용 없음 안인지. 비용 없음 합의는 확인된 합이 0이 아니면 풀린다(decisions 2026-11-29)
   */
  public record Agreed(UUID id, long total, boolean noCost) {}

  /**
   * 지금 내는 제안의 요약. 줄 전체는 저장하는 쪽({@code ProposalStateStore.proposing})이 들고 있고, 규칙은 합계 검사와 지금 안 확인에
   * 필요한 값만 본다.
   *
   * @param total 줄 금액의 합. 비용 없음 안이면 0
   * @param noCost 비용 없음 안인지
   * @param seenProposalId 화면이 본 기다리는 안({@code seenProposalId}, 06 4-6). 없었으면 null. 규칙이 지금 기다리는 안과
   *     비교한다(03 1-3)
   * @param replacesId 규칙이 [바꾸기]로 정했을 때 바뀐 내 안(05 {@code proposal.replaces_id}). 요청에서 오지 않고 {@link
   *     #replacing}으로만 채운다. 역제안이면 본 안은 상대 안이고 바꾼 안은 없다
   * @param exclude 정산 항목을 빼기로 제안하는지. 빼기 경로는 상대 안에 대한 역제안을 받지 않는다
   */
  public record Draft(
      long total, boolean noCost, UUID seenProposalId, UUID replacesId, boolean exclude) {

    /** 본 안이 없는 제안(기다리는 안을 보지 못한 화면). */
    public Draft(long total, boolean noCost) {
      this(total, noCost, null, null, false);
    }

    /** 화면이 본 기다리는 안과 함께 온 제안. 바꾸기인지는 규칙이 정한다. */
    public Draft(long total, boolean noCost, UUID seenProposalId) {
      this(total, noCost, seenProposalId, null, false);
    }

    /** 이 제안이 {@code previous}를 바꾸는 [바꾸기]라고 정한 요약. */
    public Draft replacing(UUID previous) {
      return new Draft(total, noCost, seenProposalId, previous, exclude);
    }
  }
}
