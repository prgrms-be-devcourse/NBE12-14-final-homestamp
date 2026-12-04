package com.chilsuitjo.back.proposal.service;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionStep;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.PipelineResult;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionFollowUps;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.ResidentIdGuard;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.proposal.dto.AgendaHead;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.ProposalBrief;
import com.chilsuitjo.back.proposal.dto.ProposalCommand;
import com.chilsuitjo.back.proposal.dto.ProposalResult;
import com.chilsuitjo.back.proposal.dto.ProposalView;
import com.chilsuitjo.back.proposal.entity.Proposal;
import com.chilsuitjo.back.proposal.entity.ProposalLine;
import com.chilsuitjo.back.proposal.repository.ProposalLineRepository;
import com.chilsuitjo.back.proposal.repository.ProposalRepository;
import com.chilsuitjo.back.proposal.repository.ProposalStateStore;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.rule.AgendaState;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.proposal.rule.ProposalState;
import com.chilsuitjo.back.proposal.rule.ProposalTransitions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 돈 안건 장치({@link ProposalService}). 행동은 {@link ActionPipeline}을 지나므로 여기에는 {@code @Transactional}을
 * 두지 않는다(09 3-1 트랜잭션 경계). 행동이 아닌 {@link #rebase}만 원인 행동의 트랜잭션을 요구한다({@code MANDATORY}, 새로 열지 않음).
 *
 * <p>제안·바꾸기·역제안은 {@link #propose}에서 받는다. 수리비 바탕 금액이 바뀌면 repair의 {@code
 * PaymentAmountConfirmedListener}가 {@link #rebase}를 부른다.
 */
@Service
@RequiredArgsConstructor
public class JpaProposalService implements ProposalService {

  /** 수리비 부담 줄의 종류(05 2-4 {@code proposal_line}, {@link LineKind} 주석). */
  private static final Set<LineKind> REPAIR_LINE_KINDS =
      Set.of(LineKind.TENANT, LineKind.LANDLORD, LineKind.THIRD_PARTY);

  /** 제3자 설명 길이(V1 {@code proposal_line.third_party_label varchar(30)}). */
  static final int MAX_THIRD_PARTY_LABEL = 30;

  private final ProposalRepository proposalRepository;
  private final ActionPipeline pipeline;
  private final ProposalStateStore stateStore;
  private final ProposalTransitions rules;
  private final ActionReader actionReader;
  private final ProposalLineRepository lines;
  private final ActionFollowUps followUps;

  /** 다시 쌓는 제안 행동({@link ProposalTransitions}와 같음). */
  private static final Set<ActionType> AGENDA_ACTIONS =
      Set.of(
          ActionType.PROPOSE,
          ActionType.COUNTER,
          ActionType.AGREE,
          ActionType.DISPUTE_PROPOSAL,
          ActionType.WITHDRAW);

  /** {@inheritDoc} 다시 쌓는 방법은 {@link #headAsSeen} 설명과 같다. */
  @Override
  public AgendaStatus statusAsSeen(
      UUID roomRecordId,
      AgendaRef agenda,
      BiPredicate<PartySide, Instant> sees,
      List<ConfirmedTotal> confirmedTotals) {
    return headAsSeen(roomRecordId, agenda, sees, confirmedTotals).status();
  }

  /**
   * {@inheritDoc}
   *
   * <p>{@code ProposalStateStore}가 잠근 뒤 만드는 상태를 행동마다 똑같이 만든다: 제안이면 그 안의 합계·비용 없음과 본 안을 {@code
   * Draft}로 넘기고, 저장 때처럼 head의 기다리는 안을 그 안으로 채운다. 본 안은 [바꾸기]의 {@code replaces_id} 또는 역제안의 {@code
   * counter_of_id}다. 제안 행동의 기준 금액은 null로 둬 합계 검사를 건너뛴다(그때 이미 통과한 행동이다). [맞아요] 지점에서는 그 기준 금액과 합의한 안의
   * 요약으로 {@code rebase}를 부르고({@link #rebaseAsSeen}), 그 뒤 기준 금액은 다시 비운다. 부르는 쪽의 읽기 트랜잭션 안에서 돈다(클래스
   * 설명대로 여기에는 두지 않음).
   */
  @Override
  public AgendaHead headAsSeen(
      UUID roomRecordId,
      AgendaRef agenda,
      BiPredicate<PartySide, Instant> sees,
      List<ConfirmedTotal> confirmedTotals) {
    VisibleHistory visible = visibleHistory(roomRecordId, agenda, sees);
    Map<UUID, Proposal> byId = visible.byId();
    List<ActionEntry> history = visible.actions();
    ProposalState state =
        new ProposalState(
            new AgendaState(roomRecordId, agenda, AgendaStatus.NONE, null, null, null), null);
    UUID previousAgreed = null;
    int nextTotal = 0;
    for (ActionEntry entry : history) {
      while (nextTotal < confirmedTotals.size()
          && confirmedTotals.get(nextTotal).roomSeq() < entry.roomSeq()) {
        UUID agreedBefore = state.head().agreedProposalId();
        state = rebaseAsSeen(state, byId, confirmedTotals.get(nextTotal++).total());
        if (agreedBefore != null && state.head().agreedProposalId() == null) {
          previousAgreed = agreedBefore;
        }
      }
      state = applyAsSeen(state, entry, byId);
    }
    while (nextTotal < confirmedTotals.size()) {
      UUID agreedBefore = state.head().agreedProposalId();
      state = rebaseAsSeen(state, byId, confirmedTotals.get(nextTotal++).total());
      if (agreedBefore != null && state.head().agreedProposalId() == null) {
        previousAgreed = agreedBefore;
      }
    }
    AgendaState head = state.head();
    return new AgendaHead(
        head.status(),
        head.currentProposalId(),
        head.agreedProposalId(),
        head.agreedProposalId() == null ? previousAgreed : null,
        disputeOf(head, history));
  }

  @Override
  public AgendaHead currentHead(
      UUID roomRecordId, AgendaRef agenda, BiPredicate<PartySide, Instant> sees) {
    AgendaState head = stateStore.readCurrent(roomRecordId, agenda).head();
    List<ActionEntry> history = visibleHistory(roomRecordId, agenda, sees).actions();
    UUID previousAgreed = null;
    if (head.agreedProposalId() == null) {
      previousAgreed =
          history.reversed().stream()
              .filter(entry -> entry.type() == ActionType.AGREE)
              .map(entry -> entry.target().id())
              .findFirst()
              .orElse(null);
    }
    return new AgendaHead(
        head.status(),
        head.currentProposalId(),
        head.agreedProposalId(),
        previousAgreed,
        disputeOf(head, history));
  }

  /** 안건의 제안(행 ID로)과 보는 사람에게 보이는 안건 행동(행동 번호 순). */
  private record VisibleHistory(Map<UUID, Proposal> byId, List<ActionEntry> actions) {}

  private VisibleHistory visibleHistory(
      UUID roomRecordId, AgendaRef agenda, BiPredicate<PartySide, Instant> sees) {
    if (agenda.kind() != AgendaKind.REPAIR_BURDEN) {
      throw new IllegalStateException("아직 이 안건은 다시 계산하지 않아요: " + agenda.kind());
    }
    Map<UUID, Proposal> byId = new HashMap<>();
    List<ActionEntry> history = new ArrayList<>();
    for (Proposal proposal :
        proposalRepository.findByRoomRecordIdAndRepairCaseIdOrderByCreatedAtAscIdAsc(
            roomRecordId, agenda.targetId())) {
      byId.put(proposal.getId(), proposal);
      for (ActionEntry entry :
          actionReader.findByTarget(ActionTarget.of(TargetKind.PROPOSAL, proposal.getId()))) {
        if (AGENDA_ACTIONS.contains(entry.type())
            && sees.test(entry.actorSide(), entry.createdAt())) {
          history.add(entry);
        }
      }
    }
    history.sort(Comparator.comparingLong(ActionEntry::roomSeq));
    return new VisibleHistory(byId, history);
  }

  /**
   * 지금 화면에 해당하는 이견: 기다리는 안이 없고, 이견 상태이거나 합의가 남아 있으며(합의 뒤 바꾸자는 안에 이견), 보이는 마지막 안건 행동이 이견일 때. 이견 뒤에
   * 금액이 바뀌어 합의가 풀렸으면(미정) 그 이견은 지난 일이라 보이지 않는다. 아니면 null.
   */
  private static AgendaHead.Dispute disputeOf(AgendaState head, List<ActionEntry> history) {
    if (head.currentProposalId() != null
        || history.isEmpty()
        || (head.status() != AgendaStatus.DISPUTE && head.agreedProposalId() == null)) {
      return null;
    }
    ActionEntry last = history.getLast();
    if (last.type() != ActionType.DISPUTE_PROPOSAL) {
      return null;
    }
    return new AgendaHead.Dispute(last.target().id(), last.reason(), last.createdAt());
  }

  /** 다시 쌓기에서 제안 행동 하나를 적용한다({@link #headAsSeen}). */
  private ProposalState applyAsSeen(
      ProposalState state, ActionEntry entry, Map<UUID, Proposal> byId) {
    boolean counter = entry.type() == ActionType.COUNTER;
    if (entry.type() != ActionType.PROPOSE && !counter) {
      // 동의·이견·철회는 기다림을 끝낸다(기다리는 안을 비움, ProposalTransitions 설명)
      return new ProposalState(rules.apply(state, entry).head(), null);
    }
    Proposal proposal = byId.get(entry.target().id());
    long total = proposal.isNoCost() ? 0 : lines.sumAmount(proposal.getId());
    UUID seenProposalId = counter ? proposal.getCounterOfId() : proposal.getReplacesId();
    // 기다리던 안이 행동 없이 닫혔는데 그 지점이 보이지 않았으면 비운다(ProposalTransitions.beforeReplayedPropose)
    ProposalState before = rules.beforeReplayedPropose(state, seenProposalId);
    AgendaState next =
        rules
            .apply(
                new ProposalState(
                    before.head(),
                    before.waiting(),
                    new ProposalState.Draft(total, proposal.isNoCost(), seenProposalId)),
                entry)
            .head();
    return new ProposalState(
        new AgendaState(
            next.roomRecordId(),
            next.agenda(),
            next.status(),
            proposal.getId(),
            next.agreedProposalId(),
            null),
        new ProposalState.Waiting(
            proposal.getId(), proposal.getProposedBySide(), total, proposal.isNoCost()));
  }

  /**
   * 다시 쌓기에서 보이는 [맞아요] 지점 하나를 적용한다: 그 기준 금액과 합의한 안의 요약으로 {@code rebase}를 부르고, 다음 제안 행동이 합계 검사를 건너뛰도록
   * 기준 금액을 다시 비운다.
   */
  private ProposalState rebaseAsSeen(ProposalState state, Map<UUID, Proposal> byId, long total) {
    AgendaState head = state.head();
    ProposalState.Agreed agreed = null;
    if (head.agreedProposalId() != null) {
      Proposal proposal = byId.get(head.agreedProposalId());
      if (proposal == null) {
        throw new IllegalStateException("다시 쌓은 합의의 제안이 없어요: " + head.agreedProposalId());
      }
      long agreedTotal = proposal.isNoCost() ? 0 : lines.sumAmount(proposal.getId());
      agreed = new ProposalState.Agreed(proposal.getId(), agreedTotal, proposal.isNoCost());
    }
    ProposalState rebased =
        rules.rebase(
            new ProposalState(withRequiredTotal(head, total), state.waiting(), null, agreed));
    return new ProposalState(withRequiredTotal(rebased.head(), null), rebased.waiting());
  }

  private static AgendaState withRequiredTotal(AgendaState head, Long total) {
    return new AgendaState(
        head.roomRecordId(),
        head.agenda(),
        head.status(),
        head.currentProposalId(),
        head.agreedProposalId(),
        total);
  }

  /**
   * {@inheritDoc}
   *
   * <p>pipeline 전에 입력 모양을 본다({@link #checkShape}, 틀리면 {@code VALIDATION_FAILED}, 제3자 설명이 주민등록번호 형태면
   * {@code RESIDENT_ID_BLOCKED}). 본 안이 지금 안인지·바꾸기인지·합계는 잠근 뒤 {@code ProposalTransitions}가 본다. 돌려주는
   * {@link ProposalResult#agenda()}는 {@code null}이다: 만드는 행동이라 응답은 만든 제안 ID만이다(06 4-0).
   */
  @Override
  public ProposalResult propose(
      UUID roomRecordId,
      UUID memberId,
      String idempotencyKey,
      AgendaRef agenda,
      ProposalCommand cmd) {
    ProposalCommand checked = checkShape(agenda, cmd);
    String disputeReason = blankToNull(checked.disputeReason());
    ResidentIdGuard.check(disputeReason);
    ActionType type = disputeReason == null ? ActionType.PROPOSE : ActionType.COUNTER;
    PipelineResult<ProposalState> result =
        pipeline.create(
            new ActionCommand(
                roomRecordId,
                Actor.member(memberId),
                type,
                idempotencyKey,
                null,
                null,
                null,
                disputeReason,
                Map.of()),
            stateStore.proposing(agenda, checked),
            rules);
    return new ProposalResult(result.action().target().id(), null, result.action().replayed());
  }

  /**
   * {@inheritDoc}
   *
   * <p>모양은 {@link #propose}와 같이 pipeline 전에 본다(이 메서드를 부를 때).
   */
  @Override
  public ActionStep<ProposalState> proposeStep(
      AgendaKind kind, Supplier<UUID> targetId, ProposalCommand cmd) {
    ProposalCommand checked = checkShape(new AgendaRef(kind, PLACEHOLDER), cmd);
    return ActionStep.creating(
        ActionType.PROPOSE,
        stateStore.proposingAfter(() -> new AgendaRef(kind, targetId.get()), checked),
        rules);
  }

  /**
   * 모양 검사에 넘기는 자리표 대상. {@link #proposeStep}은 앞 단계가 항목을 만들기 전(pipeline 전)에 모양을 보는데 그때는 대상 ID가 없다.
   * 검사는 안건 종류만 보므로 이 값은 어디에도 저장되지 않는다.
   */
  private static final UUID PLACEHOLDER = new UUID(0, 0);

  /**
   * {@inheritDoc}
   *
   * <p>pipeline을 지나지 않으므로 잠금·트랜잭션은 원인 행동의 것을 쓴다. 트랜잭션이 없으면 {@code MANDATORY}가 거절한다(잠금 없이 head를 옮기지
   * 않게). 읽기는 {@code ProposalStateStore.loadForRebase}, 판단은 {@code ProposalTransitions.rebase}, 쓰기는
   * {@code ProposalStateStore.saveRebased}다.
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void rebase(UUID roomRecordId, AgendaRef agenda) {
    if (agenda.kind() != AgendaKind.REPAIR_BURDEN) {
      throw new IllegalStateException("아직 이 안건은 금액이 바뀌지 않아요: " + agenda.kind());
    }
    ProposalState now = stateStore.loadForRebase(roomRecordId, agenda);
    stateStore.saveRebased(now, rules.rebase(now));
  }

  /**
   * {@inheritDoc}
   *
   * <p>트랜잭션은 {@link #rebase}와 같이 원인 행동의 것을 쓴다({@code MANDATORY}). 모양은 직접 넣은 정산 항목 안과 같은 검사를 지난다.
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public UUID reproposeFromSource(
      UUID roomRecordId, AgendaRef agenda, PartySide side, ProposalCommand cmd) {
    if (agenda.kind() != AgendaKind.SETTLEMENT_ITEM || side == null) {
      throw new IllegalStateException("정산 항목 안건과 낸 측이 있어야 해요: " + agenda);
    }
    ProposalCommand checked = checkItemShape(cmd);
    ProposalState now = stateStore.loadForSource(roomRecordId, agenda, checked);
    ProposalState next = rules.fromSource(now, side);
    UUID proposalId = stateStore.saveFromSource(now, next, side, checked);
    followUps.add(
        Actor.server(),
        ActionType.PROPOSE,
        ActionTarget.of(TargetKind.PROPOSAL, proposalId),
        Map.of(
            ProposalTransitions.SOURCE,
            ProposalTransitions.FROM_REPAIR,
            ProposalTransitions.SOURCE_SIDE,
            side.name()));
    return proposalId;
  }

  /** {@inheritDoc} 트랜잭션은 {@link #rebase}와 같다({@code MANDATORY}). */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void releaseFromSource(UUID roomRecordId, AgendaRef agenda) {
    if (agenda.kind() != AgendaKind.SETTLEMENT_ITEM) {
      throw new IllegalStateException("정산 항목 안건이어야 해요: " + agenda);
    }
    ProposalState now = stateStore.loadForSource(roomRecordId, agenda, null);
    stateStore.saveReleased(now, rules.releaseForSource(now));
  }

  /** {@inheritDoc} head는 {@code ProposalStateStore}가 안건 주인의 {@code AgendaHeadStore}로 쓴다. */
  @Override
  public void closeAllInRoom(UUID roomRecordId) {
    stateStore.clearWaitingInRoom(roomRecordId);
  }

  /** {@inheritDoc} 비용 없음 안은 줄이 없어 합이 0이다. */
  @Override
  public Optional<ProposalBrief> brief(UUID roomRecordId, UUID proposalId) {
    return proposalRepository
        .findByIdAndRoomRecordId(proposalId, roomRecordId)
        .map(p -> briefOf(p, lines.findByProposalIdOrderByCreatedAtAscIdAsc(p.getId())));
  }

  /** {@inheritDoc} 호실의 제안은 많지 않아 호실 단위로 읽고 안건으로 거른다. */
  @Override
  public List<ProposalBrief> briefs(UUID roomRecordId, AgendaRef agenda) {
    List<Proposal> proposals = proposalsOf(roomRecordId, agenda);
    Map<UUID, List<ProposalLine>> linesById = linesByProposalId(proposals);
    return proposals.stream()
        .map(p -> briefOf(p, linesById.getOrDefault(p.getId(), List.of())))
        .toList();
  }

  @Override
  public List<ActionType> availableActions(UUID roomRecordId, AgendaRef agenda, PartySide side) {
    if (side == null) {
      return List.of();
    }
    return rules.available(stateStore.readCurrent(roomRecordId, agenda), side);
  }

  /** {@inheritDoc} 호실 단위로 읽고 안건으로 거르는 것은 {@link #briefs}와 같다. */
  @Override
  public List<ProposalView> views(UUID roomRecordId, AgendaRef agenda) {
    List<Proposal> proposals = proposalsOf(roomRecordId, agenda);
    Map<UUID, List<ProposalLine>> linesById = linesByProposalId(proposals);
    return proposals.stream()
        .map(p ->
            new ProposalView(
                p.getId(),
                p.getProposedBySide(),
                p.getRound(),
                linesById.getOrDefault(p.getId(), List.of()).stream()
                    .map(line ->
                        new MoneyLine(
                            line.getLineKind(), line.getThirdPartyLabel(), line.getAmount()))
                    .toList(),
                p.isNoCost(),
                p.getCreatedAt(),
                disputeReasonOf(p)))
        .toList();
  }

  private List<Proposal> proposalsOf(UUID roomRecordId, AgendaRef agenda) {
    return proposalRepository.findByRoomRecordId(roomRecordId).stream()
        .filter(p -> p.agenda().equals(agenda))
        .sorted(Comparator.comparing(Proposal::getCreatedAt).thenComparing(Proposal::getId))
        .toList();
  }

  private Map<UUID, List<ProposalLine>> linesByProposalId(List<Proposal> proposals) {
    if (proposals.isEmpty()) {
      return Map.of();
    }
    List<UUID> proposalIds = proposals.stream().map(Proposal::getId).toList();
    return lines.findByProposalIdInOrderByCreatedAtAscIdAsc(proposalIds).stream()
        .collect(Collectors.groupingBy(ProposalLine::getProposalId));
  }

  private ProposalBrief briefOf(Proposal p, List<ProposalLine> rows) {
    long total = rows.stream().mapToLong(ProposalLine::getAmount).sum();
    LineKind kind = rows.size() == 1 ? rows.get(0).getLineKind() : null;
    return new ProposalBrief(
        p.getId(),
        p.getProposedBySide(),
        total,
        p.getCreatedAt(),
        kind,
        p.isExclude(),
        p.getReason(),
        disputeReasonOf(p));
  }

  /**
   * 역제안에 남긴 이견 사유. 사유는 제안 행이 아니라 그 안을 만든 {@code COUNTER} 행동의 {@code reason}에 있다(05 2-3, decisions
   * 2026-11-19). 역제안이 아니면({@code counter_of_id} 없음) 행동을 읽지 않고 null이다.
   */
  private String disputeReasonOf(Proposal p) {
    if (p.getCounterOfId() == null) {
      return null;
    }
    return actionReader.findByTarget(ActionTarget.of(TargetKind.PROPOSAL, p.getId())).stream()
        .filter(entry -> entry.type() == ActionType.COUNTER)
        .map(ActionEntry::reason)
        .findFirst()
        .orElse(null);
  }

  /**
   * {@inheritDoc}
   *
   * <p>잠글 호실은 제안 행에서 찾는다. 제안은 덧붙이기만 하는 행이라 잠금 전에 읽어도 된다. 남의 호실 제안이면 pipeline 잠금의 당사자 확인에서 막힌다. 측·지금
   * 안인지·합계는 잠근 뒤 {@code ProposalTransitions}가 본다.
   */
  @Override
  public ProposalResult agree(UUID proposalId, UUID memberId, String idempotencyKey) {
    return onWaiting(proposalId, memberId, idempotencyKey, ActionType.AGREE, null);
  }

  /**
   * {@inheritDoc}
   *
   * <p>사유는 pipeline 전에 주민등록번호 형태를 막고({@code RESIDENT_ID_BLOCKED}, 03 6-1), 공백뿐이면 없는 것으로 넘긴다. 사유가 없을
   * 때의 {@code REASON_REQUIRED}는 잠근 뒤 {@code ProposalTransitions}가 본다. 나머지는 {@link #agree}와 같다.
   */
  @Override
  public ProposalResult dispute(
      UUID proposalId, UUID memberId, String idempotencyKey, String reason) {
    ResidentIdGuard.check(reason);
    return onWaiting(
        proposalId, memberId, idempotencyKey, ActionType.DISPUTE_PROPOSAL, blankToNull(reason));
  }

  /**
   * {@inheritDoc}
   *
   * <p>본문이 없다(06 4-6). 지금 안인지·낸 측인지는 잠근 뒤 {@code ProposalTransitions}가 본다. 나머지는 {@link #agree}와 같다.
   */
  @Override
  public ProposalResult withdraw(UUID proposalId, UUID memberId, String idempotencyKey) {
    return onWaiting(proposalId, memberId, idempotencyKey, ActionType.WITHDRAW, null);
  }

  /**
   * 기다리는 안에 대한 행동(상대의 동의·이견, 낸 쪽의 철회). 대상은 제안이고 새 기록을 만들지 않는다. 누가 할 수 있는지는 행동마다 다르고 잠근 뒤 규칙이 본다.
   */
  private ProposalResult onWaiting(
      UUID proposalId, UUID memberId, String idempotencyKey, ActionType type, String reason) {
    UUID roomRecordId =
        proposalRepository
            .findById(proposalId)
            .map(Proposal::getRoomRecordId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    PipelineResult<ProposalState> result =
        pipeline.execute(
            new ActionCommand(
                roomRecordId,
                Actor.member(memberId),
                type,
                idempotencyKey,
                ActionTarget.of(TargetKind.PROPOSAL, proposalId),
                null,
                null,
                reason,
                Map.of()),
            stateStore,
            rules);
    return new ProposalResult(proposalId, null, result.action().replayed());
  }

  /**
   * 안건 종류에 맞는 제안 모양인지 본다(D-2a: 돈 안건 장치의 규칙이라 여기서 본다). 수리비 부담은:
   *
   * <ul>
   *   <li>비용 없음이면 줄이 없고, 아니면 줄이 하나 이상(03 E "부담 안의 모양")
   *   <li>줄 종류는 집주인·세입자·제3자, 금액은 0 이상, 합이 {@code long}을 넘지 않음. 한 줄이 0원인 것은 받지만 합계가 0원이면 거절한다(비용
   *       없음으로 제안)
   *   <li>제3자 줄에만 설명이 있고 꼭 있으며 30자 이하(03 E "제3자는 짧은 설명만", V1). 주민등록번호 형태는 막는다(03 6-1)
   *   <li>빼기·사유는 정산 항목에만 있다(05 {@code proposal.reason}). 빈 사유는 없는 것으로 본다
   * </ul>
   *
   * @return 빈 사유를 비운 명령(본 안은 그대로)
   */
  private static ProposalCommand checkShape(AgendaRef agenda, ProposalCommand cmd) {
    if (agenda.kind() == AgendaKind.DEPOSIT) {
      return checkDepositShape(cmd);
    }
    if (agenda.kind() == AgendaKind.SETTLEMENT_ITEM) {
      return checkItemShape(cmd);
    }
    if (agenda.kind() != AgendaKind.REPAIR_BURDEN) {
      throw new IllegalStateException("아직 이 안건의 제안은 받지 않아요: " + agenda.kind());
    }
    if (cmd == null || cmd.exclude() || blankToNull(cmd.reason()) != null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    List<MoneyLine> lines = cmd.lines() == null ? List.of() : cmd.lines();
    if (cmd.noCost() == !lines.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    long total = 0;
    for (MoneyLine line : lines) {
      // Set.of는 null을 물으면 예외라 종류가 없는지 먼저 본다
      if (line == null
          || line.kind() == null
          || !REPAIR_LINE_KINDS.contains(line.kind())
          || line.amount() < 0) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
      String label = line.thirdPartyLabel();
      if (line.kind() == LineKind.THIRD_PARTY) {
        if (label == null || label.isBlank() || label.length() > MAX_THIRD_PARTY_LABEL) {
          throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        ResidentIdGuard.check(label);
      } else if (label != null) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
      try {
        total = Math.addExact(total, line.amount());
      } catch (ArithmeticException overflow) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
    }
    // 돈이 들지 않는 건은 비용 없음으로만 남긴다: 0원 줄 안이 합의되면 NO_COST와 같은 뜻의 AGREED가 생김(decisions 2026-11-26)
    if (!cmd.noCost() && total == 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    return new ProposalCommand(
        lines, cmd.noCost(), false, null, cmd.seenProposalId(), cmd.disputeReason());
  }

  /**
   * 보증금 제안의 모양(05 2-4 {@code proposal_line} {@code DEPOSIT}, 06 SET-1): 보증금 줄 하나, 금액은 1 이상, 설명 없음.
   * 비용 없음·빼기·사유는 없다.
   */
  private static ProposalCommand checkDepositShape(ProposalCommand cmd) {
    if (cmd == null
        || cmd.noCost()
        || cmd.exclude()
        || blankToNull(cmd.reason()) != null
        || cmd.lines() == null
        || cmd.lines().size() != 1) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    MoneyLine line = cmd.lines().get(0);
    if (line == null
        || line.kind() != LineKind.DEPOSIT
        || line.thirdPartyLabel() != null
        || line.amount() < 1) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    return new ProposalCommand(List.of(line), false, false, null, cmd.seenProposalId());
  }

  /**
   * 정산 항목 사유 길이. V1 {@code proposal.reason}은 {@code text}라 고친 내용 사유({@code
   * CorrectionService.MAX_REASON})와 같은 한도를 둔다.
   */
  static final int MAX_ITEM_REASON = 2000;

  /**
   * 정산 항목 제안의 모양(03 I, 06 SET-2). 사유는 꼭 있고({@code REASON_REQUIRED}) 2000자 이하이며 주민등록번호 형태는 막는다. 빼기
   * 안은 줄이 없고, 금액 안은 공제({@code DEDUCT})·추가({@code ADD}) 줄 하나에 금액 0 이상·설명 없음. 새 항목을 넣을 때는 정산 진입점에서 1원
   * 이상인지 확인한다. 비용 없음 안은 없다.
   */
  private static ProposalCommand checkItemShape(ProposalCommand cmd) {
    if (cmd == null || cmd.noCost()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    String reason = blankToNull(cmd.reason());
    if (reason == null) {
      throw new BusinessException(ErrorCode.REASON_REQUIRED);
    }
    if (reason.codePointCount(0, reason.length()) > MAX_ITEM_REASON) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    ResidentIdGuard.check(reason);
    List<MoneyLine> lines = cmd.lines() == null ? List.of() : cmd.lines();
    if (cmd.exclude()) {
      if (!lines.isEmpty()) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
      return new ProposalCommand(List.of(), false, true, reason, cmd.seenProposalId());
    }
    if (lines.size() != 1) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    MoneyLine line = lines.get(0);
    if (line == null
        || (line.kind() != LineKind.DEDUCT && line.kind() != LineKind.ADD)
        || line.thirdPartyLabel() != null
        || line.amount() < 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    return new ProposalCommand(
        List.of(line), false, false, reason, cmd.seenProposalId(), cmd.disputeReason());
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text;
  }
}
