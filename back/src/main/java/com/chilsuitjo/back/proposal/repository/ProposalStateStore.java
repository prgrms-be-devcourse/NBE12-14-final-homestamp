package com.chilsuitjo.back.proposal.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.notification.service.WaitService;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.ProposalCommand;
import com.chilsuitjo.back.proposal.entity.Proposal;
import com.chilsuitjo.back.proposal.entity.ProposalLine;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.rule.AgendaState;
import com.chilsuitjo.back.proposal.rule.ProposalState;
import com.chilsuitjo.back.proposal.service.AgendaHeadStore;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 돈 안건 상태 읽기·쓰기({@code StateStore<ProposalState>}, 09 3-1). 규칙은 검사하지 않는다(규칙은 {@code
 * ProposalTransitions}에만). head는 안건 주인의 {@link AgendaHeadStore}로만 읽고 쓴다(decisions 2026-11-24).
 *
 * <p><b>기다리는 안</b>은 head의 {@code currentProposalId}만으로 정한다. 그래서 기다림이 끝나는 행동(동의·이견·거둠, 금액이 바뀌어 풀림)은
 * 늘 그 칸을 비운다. 응답 요청은 상대에게 물을 수 있을 때만 함께 열리므로({@link #canAsk}), 연결 전이나 공유 중단 중에 낸 안은 요청 없이 기다린다(03
 * 1-4 "연결 전 상대" ②, 03 B). 그 안의 요청은 상대가 연결하거나 다시 공유한 뒤 연다(#471).
 *
 * <p>이 빈은 동의({@code AGREE})·이견({@code DISPUTE_PROPOSAL})·철회({@code WITHDRAW})에 쓴다. 제안({@code
 * PROPOSE}, [바꾸기] 포함)처럼 금액 줄을 들고 가야 하는 행동은 그 요청만 쓰는 저장 방법({@link #proposing})을 만든다({@code
 * RepairStateStore.registering}과 같은 모양). 바탕 금액이 바뀌는 일은 행동이 아니라 pipeline을 지나지 않아 {@link
 * #loadForRebase}·{@link #saveRebased}로 따로 읽고 쓴다.
 */
@Component
public class ProposalStateStore implements StateStore<ProposalState> {

  private final ProposalRepository proposals;
  private final ProposalLineRepository lines;
  private final Map<AgendaKind, AgendaHeadStore> heads;
  private final WaitService waits;
  private final CounterpartReader parties;
  private final ActionRequestContext requestContext;
  private final InAppNotifier inApp;

  public ProposalStateStore(
      ProposalRepository proposals,
      ProposalLineRepository lines,
      List<AgendaHeadStore> heads,
      WaitService waits,
      CounterpartReader parties,
      ActionRequestContext requestContext,
      InAppNotifier inApp) {
    this.proposals = proposals;
    this.lines = lines;
    this.heads = byKind(heads);
    this.waits = waits;
    this.parties = parties;
    this.requestContext = requestContext;
    this.inApp = inApp;
  }

  /**
   * 제안({@code PROPOSE}, 06 MONEY-3)의 저장 방법. 이 요청의 안건과 금액 줄을 들고 있다. {@code ActionPipeline.create}로
   * 연다(새 제안 행을 만드는 행동). 입력 모양은 서비스가 먼저 본다.
   *
   * @param agenda 제안할 안건
   * @param cmd 금액 줄·비용 없음
   */
  public StateStore<ProposalState> proposing(AgendaRef agenda, ProposalCommand cmd) {
    return new Proposing(() -> agenda, cmd);
  }

  /**
   * 같은 요청의 앞 단계가 만든 안건에 첫 제안을 내는 저장 방법(정산 항목 넣기 = 항목 행 + 첫 제안, 06 SET-2). pipeline은 부모를 대상으로 주고 자식을
   * 만드는 단계를 막으므로(대상 없이 만드는 단계), 안건은 처음 읽을 때 {@code agenda}에서 받는다. 앞 단계의 {@code save}가 끝난 뒤라 그때는 만든
   * ID가 있다.
   *
   * @param agenda 앞 단계가 만든 안건(처음 읽을 때 한 번 부름)
   * @param cmd 금액 줄·빼기·사유
   */
  public StateStore<ProposalState> proposingAfter(Supplier<AgendaRef> agenda, ProposalCommand cmd) {
    return new Proposing(agenda, cmd);
  }

  /**
   * 행동의 대상 제안이 붙은 안건의 지금 상태. {@code waiting}은 대상 제안이 아니라 <b>head가 가리키는 안</b>이다(옛 화면에서 지난 안을 누르면
   * {@code apply}가 두 ID를 비교해 {@code NOT_CURRENT_PROPOSAL}로 거절한다).
   *
   * @throws BusinessException 대상 제안이 없거나 다른 호실이면 {@code NOT_FOUND}
   */
  @Override
  public ProposalState load(ActionCommand command) {
    UUID roomRecordId = command.roomRecordId();
    Proposal target =
        proposals
            .findByIdAndRoomRecordId(command.target().id(), roomRecordId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    AgendaRef agenda = target.agenda();
    AgendaState head = headOf(agenda.kind()).load(roomRecordId, agenda.targetId());
    return new ProposalState(head, waiting(head));
  }

  /** {@code apply}가 정한 head를 쓰고, 기다림이 끝났으면 그 안건의 응답 요청을 닫는다. */
  @Override
  public SavedState save(ActionCommand command, ProposalState next) {
    AgendaState head = next.head();
    switch (command.type()) {
      // 동의·이견은 둘 다 상대의 답이라 그 안건의 응답 요청을 "답함"으로 닫는다
      case AGREE, DISPUTE_PROPOSAL -> {
        headOf(head.agenda().kind()).save(head);
        waits.answered(requestTarget(head.agenda()), RequestKind.PROPOSAL, command.actor().side());
        // 수리비 나누기 안의 이견은 제안한 측에 알려 준다(03 E 433 "서비스 안 알림"). 동의·정산 항목·보증금은 03 표가 정하지 않아 보내지 않는다
        if (command.type() == ActionType.DISPUTE_PROPOSAL
            && head.agenda().kind() == AgendaKind.REPAIR_BURDEN) {
          notifyDisputed(head, command.actor().side());
        }
      }
      // 철회는 요청한 측이 거둔 것이라 "거둠"으로 닫고 문자는 없다(03 E "제안 철회", 06 MONEY-3g)
      case WITHDRAW -> {
        headOf(head.agenda().kind()).save(head);
        waits.withdrawn(requestTarget(head.agenda()), RequestKind.PROPOSAL, command.actor().side());
      }
      default -> throw new IllegalStateException("아직 저장할 수 없는 행동이에요: " + command.type());
    }
    return SavedState.unchanged();
  }

  /**
   * 안건의 지금 head(기준 금액 포함)와 기다리는 안. 잠그지 않고 읽기만 한다. 화면의 버튼을 실제 요청과 같은 상태로 계산할 때 쓴다({@code
   * ProposalService.availableActions}).
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 안건
   */
  public ProposalState readCurrent(UUID roomRecordId, AgendaRef agenda) {
    AgendaState head = headOf(agenda.kind()).load(roomRecordId, agenda.targetId());
    return new ProposalState(head, waiting(head));
  }

  /**
   * 바탕 금액이 바뀔 때({@code ProposalService.rebase}) 볼 안건 상태. head·기다리는 안에 더해 합의한 안의 요약({@link
   * ProposalState#agreed()})을 채운다. 원인 행동이 호실을 잠근 트랜잭션 안에서 불린다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 바탕 금액이 바뀐 안건
   */
  public ProposalState loadForRebase(UUID roomRecordId, AgendaRef agenda) {
    AgendaState head = headOf(agenda.kind()).load(roomRecordId, agenda.targetId());
    return new ProposalState(head, waiting(head), null, agreed(head));
  }

  /**
   * {@code ProposalTransitions.rebase}가 정한 head를 쓴다. 바뀐 것이 없으면 쓰지 않는다(금액이 그대로여도 불림, decisions
   * 2026-11-24). 기다리던 안이 닫혔으면 그 안건의 응답 요청을 "금액이 바뀌어 닫힘"({@code AMOUNT_CHANGED})으로 닫아 재통지를 멈춘다(05
   * {@code proposal} ④). 행동은 남기지 않는다(decisions 2026-11-17).
   *
   * <p>head가 바뀌었으면 두 사람에게 알려 준다({@link #notifyTotalChanged}). 규칙은 안을 내리기만 하므로 head가 바뀌었다는 것은 합의가
   * 풀렸거나 기다리던 안이 닫혔다는 뜻이다. 둘 다 일어나도 알림은 한 번이다.
   *
   * @param now {@link #loadForRebase}가 읽은 상태
   * @param next 규칙이 정한 다음 상태
   */
  public void saveRebased(ProposalState now, ProposalState next) {
    AgendaState head = next.head();
    if (head.equals(now.head())) {
      return;
    }
    headOf(head.agenda().kind()).save(head);
    if (now.waiting() != null && next.waiting() == null) {
      waits.close(requestTarget(head.agenda()), RequestKind.PROPOSAL, ClosedReason.AMOUNT_CHANGED);
    }
    notifyTotalChanged(head);
  }

  /**
   * 수리 건 금액으로 다시 맞출 때({@code ProposalService.reproposeFromSource}·{@code releaseFromSource}, 06
   * SET-2c) 볼 정산 항목 안건 상태. 원인 행동이 호실을 잠근 트랜잭션 안에서 불린다.
   *
   * @param cmd 새 안의 줄(풀기만 할 때는 null이고 {@code draft}도 null)
   */
  public ProposalState loadForSource(UUID roomRecordId, AgendaRef agenda, ProposalCommand cmd) {
    AgendaState head = headOf(agenda.kind()).load(roomRecordId, agenda.targetId());
    ProposalState.Draft draft =
        cmd == null
            ? null
            : new ProposalState.Draft(
                cmd.lines().stream().mapToLong(MoneyLine::amount).sum(), false);
    return new ProposalState(head, waiting(head), draft);
  }

  /**
   * {@code ProposalTransitions.fromSource}가 정한 상태를 쓴다. 새 안 행·줄을 쓰고 head가 새 안을 가리키게 한다.
   *
   * <ul>
   *   <li>규칙이 같은 측 안을 바꾸는 것으로 정했으면({@code replacesId}) 회차는 그대로이고 응답 요청은 {@code restart}로 같은 요청에
   *       묶는다(문자는 다시 가지 않음, 03 1-2 "바꾸기")
   *   <li>아니면 회차 + 1이고, 기다리던 안의 요청은 "금액이 바뀌어 닫힘"({@code AMOUNT_CHANGED})으로 닫은 뒤 새로 연다
   *   <li>상대에게 물을 수 없으면({@link #canAsk}) 요청을 열지 않는다. 상대가 공유를 그만둔 동안 같은 측 안을 바꿨으면 남은 요청(미확인 포함)을
   *       {@code SHARING_STOPPED}로 닫는다(사람의 [바꾸기]와 같음, #471). 새 안은 다시 공유할 때 묻는다
   * </ul>
   *
   * @return 새 안 ID
   */
  public UUID saveFromSource(
      ProposalState now, ProposalState next, PartySide side, ProposalCommand cmd) {
    AgendaState decided = next.head();
    UUID roomRecordId = decided.roomRecordId();
    AgendaRef agenda = decided.agenda();
    UUID replacesId = next.draft() == null ? null : next.draft().replacesId();
    RequestTarget target = requestTarget(agenda);
    if (replacesId == null && now.waiting() != null) {
      waits.close(target, RequestKind.PROPOSAL, ClosedReason.AMOUNT_CHANGED);
    }
    Instant at = requestContext.at();
    int round =
        replacesId != null
            ? roundOf(replacesId)
            : proposals.maxRoundOfSettlementItem(roomRecordId, agenda.targetId()) + 1;
    Proposal proposal =
        proposals.save(
            Proposal.forSettlementItem(
                roomRecordId,
                agenda.targetId(),
                side,
                null,
                replacesId,
                round,
                cmd.exclude(),
                cmd.reason(),
                at));
    UUID proposalId = proposal.getId();
    for (MoneyLine line : cmd.lines()) {
      lines.save(
          new ProposalLine(
              roomRecordId, proposalId, line.kind(), line.thirdPartyLabel(), line.amount(), at));
    }
    headOf(agenda.kind())
        .save(
            new AgendaState(
                roomRecordId,
                agenda,
                decided.status(),
                proposalId,
                decided.agreedProposalId(),
                decided.requiredTotal()));
    if (canAsk(roomRecordId, side)) {
      OpenRequestCommand request =
          new OpenRequestCommand(roomRecordId, RequestKind.PROPOSAL, target, side);
      if (replacesId != null) {
        waits.restart(request);
      } else {
        waits.open(request);
      }
    } else if (replacesId != null
        && parties.read(roomRecordId, side).counterpartSharingStoppedApplies()) {
      // 상대가 공유를 그만둔 동안 같은 측 안을 바꿨으면 바꾸기 전 안에 남은 요청(미확인 포함)을 닫는다. 새 안은 다시 공유할 때 묻는다
      // (사람의 [바꾸기]와 같음, Proposing.save)
      waits.close(target, RequestKind.PROPOSAL, ClosedReason.SHARING_STOPPED);
    }
    return proposalId;
  }

  /**
   * {@code ProposalTransitions.releaseForSource}가 정한 head를 쓴다. 바뀐 것이 없으면 쓰지 않는다. 기다리던 안이 닫혔으면 그 요청을
   * "금액이 바뀌어 닫힘"으로 닫는다. 행동은 남기지 않는다({@link #saveRebased}와 같음).
   */
  public void saveReleased(ProposalState now, ProposalState next) {
    AgendaState head = next.head();
    if (head.equals(now.head())) {
      return;
    }
    headOf(head.agenda().kind()).save(head);
    if (now.waiting() != null) {
      waits.close(requestTarget(head.agenda()), RequestKind.PROPOSAL, ClosedReason.AMOUNT_CHANGED);
    }
  }

  /**
   * 두 사람에게 "전체 금액이 바뀌었어요"를 알려 준다({@code REPAIR_TOTAL_CHANGED}, 03 E "(자동) 지불 합계 변경"). 누구의 차례도 아니라
   * 응답 요청·문자는 없다. 연결된 회원에게만 보내고, 어느 쪽이든 공유 중단 제한이 살아 있으면 보내지 않는다(사진 추가 알림과 같은 조건).
   */
  private void notifyTotalChanged(AgendaState head) {
    // 두 사람을 다 쓰므로 어느 측으로 읽어도 같다
    RoomParties room = parties.read(head.roomRecordId(), PartySide.TENANT);
    if (room.mySharingStoppedApplies() || room.counterpartSharingStoppedApplies()) {
      return;
    }
    for (PartyFacts party : List.of(room.mine(), room.counterpart())) {
      if (party.presence() == PartyPresence.CONNECTED && party.memberId() != null) {
        inApp.notify(
            new InfoCommand(
                party.memberId(),
                head.roomRecordId(),
                InAppTopic.REPAIR_TOTAL_CHANGED,
                requestTarget(head.agenda())));
      }
    }
  }

  /**
   * 이견을 남긴 측의 상대(그 안을 낸 측)에게 "수리비 나누기 안에 이견"을 알려 준다(03 E 433, 문자 없음). 사유 글은 담지 않는다. 연결된 회원에게만 보내고
   * 어느 쪽이든 공유 중단 제한이 살아 있으면 보내지 않는다({@link #notifyTotalChanged}와 같은 조건).
   */
  private void notifyDisputed(AgendaState head, PartySide side) {
    if (side == null) {
      return;
    }
    RoomParties room = parties.read(head.roomRecordId(), side);
    PartyFacts counterpart = room.counterpart();
    if (counterpart.presence() != PartyPresence.CONNECTED
        || counterpart.memberId() == null
        || room.mySharingStoppedApplies()
        || room.counterpartSharingStoppedApplies()) {
      return;
    }
    inApp.notify(
        new InfoCommand(
            counterpart.memberId(),
            head.roomRecordId(),
            InAppTopic.REPAIR_COST_DISPUTED,
            requestTarget(head.agenda())));
  }

  private final class Proposing implements StateStore<ProposalState> {

    private final Supplier<AgendaRef> agendaSource;
    private final List<MoneyLine> lineItems;
    private final boolean noCost;
    private final boolean exclude;
    private final String reason;
    private final UUID seenProposalId;

    /** {@link #agenda()}가 처음 부를 때 {@code agendaSource}에서 한 번 읽어 둔 안건. */
    private AgendaRef resolvedAgenda;

    private Proposing(Supplier<AgendaRef> agendaSource, ProposalCommand cmd) {
      this.agendaSource = agendaSource;
      this.lineItems = cmd.lines() == null ? List.of() : List.copyOf(cmd.lines());
      this.noCost = cmd.noCost();
      this.exclude = cmd.exclude();
      this.reason = cmd.reason();
      this.seenProposalId = cmd.seenProposalId();
    }

    private AgendaRef agenda() {
      if (resolvedAgenda == null) {
        resolvedAgenda = Objects.requireNonNull(agendaSource.get(), "제안할 안건이 없어요");
      }
      return resolvedAgenda;
    }

    /**
     * 처음 요청은 대상이 없어(만드는 행동) 들고 있는 안건의 head와 제안 요약을 읽는다. 다른 호실의 대상이면 {@code NOT_FOUND}(head 저장소). 같은
     * 키로 다시 온 요청은 pipeline이 만든 제안을 대상으로 다시 읽으므로 {@link ProposalStateStore#load}와 같고, 요약은 없다.
     */
    @Override
    public ProposalState load(ActionCommand command) {
      if (command.target() != null) {
        return ProposalStateStore.this.load(command);
      }
      AgendaRef agenda = agenda();
      AgendaState head = headOf(agenda.kind()).load(command.roomRecordId(), agenda.targetId());
      long total = noCost ? 0 : lineItems.stream().mapToLong(MoneyLine::amount).sum();
      return new ProposalState(
          head,
          waiting(head),
          new ProposalState.Draft(total, noCost, seenProposalId, null, exclude));
    }

    /**
     * 제안 행과 줄을 쓰고, head가 새 안을 가리키게 하고, 상대에게 물을 수 있으면({@link ProposalStateStore#canAsk}) 응답 요청을
     * 연다(03 E "응답 필요"). 시각은 행동 기록과 같은 {@code at()}이다.
     *
     * <p>새 제안이면 회차는 그 안건의 마지막 회차 + 1이고(호실을 잠근 뒤라 겹치지 않음) 응답 요청을 새로 연다. {@code apply}가 [바꾸기]로
     * 정했으면({@link ProposalState.Draft#replacesId()}) {@code replaces_id}를 채우고 회차는 바꾼 안 그대로이며(주고받은
     * 횟수를 셈, decisions 2026-11-29) 응답 요청은 {@code restart}로 같은 요청에 묶는다(미확인이었으면 기다림으로, 기한은 바꾼 시각부터,
     * 06 MONEY-3f). 역제안이면 상대 안을 {@code counter_of_id}에 기록하고 이전 요청에 답한 뒤 반대 방향으로 새 요청을 연다.
     *
     * <p>물을 수 없으면 {@code open}·{@code restart} 둘 다 부르지 않는다. 제안 행·줄·head는 그대로 써서 혼자 낸 안으로 기다린다(연결
     * 전에도 혼자 제안할 수 있고 요청·문자만 없다, 03 1-4 "연결 전 상대" ②). 상대가 공유를 그만둔 동안의 [바꾸기]면 바꾸기 전 안에 남은 요청(미확인
     * 포함)을 {@code SHARING_STOPPED}로 닫는다(#471). 바뀐 안은 다시 공유할 때 새 요청으로 묻는다.
     *
     * <p>{@code apply}는 새 안의 ID를 모르므로 head의 기다리는 안은 여기서 채운다. 상태·합의는 {@code apply}가 정한 그대로다.
     */
    @Override
    public SavedState save(ActionCommand command, ProposalState next) {
      UUID roomRecordId = command.roomRecordId();
      PartySide side = command.actor().side();
      Instant at = requestContext.at();
      UUID replacesId = next.draft().replacesId();
      UUID counterOfId =
          command.type() == ActionType.COUNTER ? next.draft().seenProposalId() : null;
      AgendaRef agenda = agenda();
      Proposal proposal =
          proposals.save(newProposal(roomRecordId, side, at, replacesId, counterOfId));
      UUID proposalId = proposal.getId();
      for (MoneyLine line : lineItems) {
        lines.save(
            new ProposalLine(
                roomRecordId, proposalId, line.kind(), line.thirdPartyLabel(), line.amount(), at));
      }
      AgendaState decided = next.head();
      headOf(agenda.kind())
          .save(
              new AgendaState(
                  roomRecordId,
                  agenda,
                  decided.status(),
                  proposalId,
                  decided.agreedProposalId(),
                  decided.requiredTotal()));
      if (counterOfId != null) {
        waits.answered(requestTarget(agenda), RequestKind.PROPOSAL, side);
      }
      if (!canAsk(roomRecordId, side)) {
        // 상대가 공유를 그만둔 동안 [바꾸기]하면 바꾸기 전 안에 남은 요청(미확인 포함)은 더 답할 안이 아니다. 새 안은 다시 공유할 때 새 요청으로
        // 묻는다(03 1-4 "다시 공유한 뒤 새 확인 요청", CONS-3 병합 조건 2, #471)
        if (replacesId != null
            && parties.read(roomRecordId, side).counterpartSharingStoppedApplies()) {
          waits.close(requestTarget(agenda), RequestKind.PROPOSAL, ClosedReason.SHARING_STOPPED);
        }
        return SavedState.created(ActionTarget.of(TargetKind.PROPOSAL, proposalId));
      }
      OpenRequestCommand request =
          new OpenRequestCommand(roomRecordId, RequestKind.PROPOSAL, requestTarget(agenda), side);
      if (replacesId != null) {
        waits.restart(request);
      } else {
        waits.open(request);
      }
      return SavedState.created(ActionTarget.of(TargetKind.PROPOSAL, proposalId));
    }

    /**
     * 안건 종류마다 제안 행을 만든다. 정산 항목 안은 빼기 여부와 사유를 함께 남긴다(SET-2).
     *
     * @param replacesId [바꾸기]로 바꾼 내 안
     * @param counterOfId 역제안에 답한 상대 안
     */
    private Proposal newProposal(
        UUID roomRecordId, PartySide side, Instant at, UUID replacesId, UUID counterOfId) {
      AgendaRef agenda = agenda();
      Integer linkedRound = null;
      if (replacesId != null) {
        linkedRound = roundOf(replacesId);
      } else if (counterOfId != null) {
        linkedRound = roundOf(counterOfId) + 1;
      }
      return switch (agenda.kind()) {
        case REPAIR_BURDEN -> {
          int round =
              linkedRound != null
                  ? linkedRound
                  : proposals.maxRoundOfRepairCase(roomRecordId, agenda.targetId()) + 1;
          yield Proposal.forRepairCase(
              roomRecordId, agenda.targetId(), side, counterOfId, replacesId, round, noCost, at);
        }
        case DEPOSIT -> {
          int round =
              linkedRound != null
                  ? linkedRound
                  : proposals.maxRoundOfDeposit(roomRecordId, agenda.targetId()) + 1;
          yield Proposal.forDeposit(
              roomRecordId, agenda.targetId(), side, null, replacesId, round, at);
        }
        case SETTLEMENT_ITEM -> {
          int round =
              linkedRound != null
                  ? linkedRound
                  : proposals.maxRoundOfSettlementItem(roomRecordId, agenda.targetId()) + 1;
          yield Proposal.forSettlementItem(
              roomRecordId,
              agenda.targetId(),
              side,
              counterOfId,
              replacesId,
              round,
              exclude,
              reason,
              at);
        }
      };
    }
  }

  /**
   * 그 호실의 기다리는 안을 모두 비운다({@code ProposalService.closeAllInRoom}, 정산 완료). 제안이 하나라도 있었던 안건만 본다(기다리는
   * 안은 늘 그 안건의 제안이다). 상태와 합의는 그대로 쓴다. 호실을 잠근 트랜잭션 안에서 부른다.
   */
  public void clearWaitingInRoom(UUID roomRecordId) {
    Set<AgendaRef> agendas = new LinkedHashSet<>();
    for (Proposal proposal : proposals.findByRoomRecordId(roomRecordId)) {
      agendas.add(proposal.agenda());
    }
    for (AgendaRef agenda : agendas) {
      AgendaHeadStore store = headOf(agenda.kind());
      AgendaState head = store.load(roomRecordId, agenda.targetId());
      if (head.currentProposalId() == null) {
        continue;
      }
      store.save(
          new AgendaState(
              roomRecordId,
              agenda,
              head.status(),
              null,
              head.agreedProposalId(),
              head.requiredTotal()));
    }
  }

  /**
   * 제안한 측이 상대에게 {@code PROPOSAL} 요청을 열 수 있나. 상대가 <b>연결된 회원</b>이고 양쪽 공유 중단 제한이 없고 호실 단계가 열 수 있을
   * 때만이다. 초대만 했거나(연결 전) 자리가 비었으면 돈은 요청 없이 혼자 남기고(03 1-4 "연결 전 상대" ②, 불변식 20, #478), 상대가 공유를 그만둔
   * 동안에는 그 사람에게 새 확인 요청을 만들지 않는다(03 B, #314).
   *
   * <p>조건은 지불의 금액 확인 요청({@code PaymentStateStore.openAmountConfirm})과 같게 둔다. 내 공유 중단과 호실 단계({@code
   * canOpen} 둘)는 pipeline({@code RoomGate})이 {@code SHARING_STOPPED}·{@code SETTLED}로 먼저 거절해 여기 오지
   * 않지만, 두 곳이 같은 판단을 쓰도록 함께 본다. D의 공통 함수("지금 물을 수 있나", #314)가 생기면 두 곳 모두 그것으로 바꾼다.
   */
  private boolean canAsk(UUID roomRecordId, PartySide side) {
    RoomParties room = parties.read(roomRecordId, side);
    return room.counterpart().presence() == PartyPresence.CONNECTED
        && !room.mySharingStoppedApplies()
        && !room.counterpartSharingStoppedApplies()
        && room.canOpen(RequestKind.PROPOSAL)
        && waits.canOpen(roomRecordId, RequestKind.PROPOSAL);
  }

  /**
   * 바꾸기 또는 역제안의 대상 회차. 같은 트랜잭션의 {@code load}가 기다리는 안으로 이미 읽은 행이라 {@code findById}로 1차 캐시에서 꺼낸다(SQL
   * 없음). 규칙이 지금 기다리는 안만 바꾸기로 받으므로 없을 수 없다.
   */
  private int roundOf(UUID proposalId) {
    return proposals
        .findById(proposalId)
        .map(Proposal::getRound)
        .orElseThrow(() -> new IllegalStateException("보고 제안한 안이 없어요: " + proposalId));
  }

  /** head가 가리키는 합의한 안의 요약. 합의가 없으면 null. */
  private ProposalState.Agreed agreed(AgendaState head) {
    UUID agreedId = head.agreedProposalId();
    if (agreedId == null) {
      return null;
    }
    // head와 제안은 V1 복합 FK로 같은 호실·같은 안건이라 없을 수 없다
    Proposal agreed =
        proposals
            .findByIdAndRoomRecordId(agreedId, head.roomRecordId())
            .orElseThrow(() -> new IllegalStateException("head가 없는 제안을 가리켜요: " + agreedId));
    return new ProposalState.Agreed(
        agreed.getId(), agreed.isNoCost() ? 0 : lines.sumAmount(agreedId), agreed.isNoCost());
  }

  /** head가 가리키는 기다리는 안의 요약. 가리키는 안이 없으면 null. */
  private ProposalState.Waiting waiting(AgendaState head) {
    UUID currentId = head.currentProposalId();
    if (currentId == null) {
      return null;
    }
    // head와 제안은 V1 복합 FK로 같은 호실·같은 안건이라 없을 수 없다
    Proposal current =
        proposals
            .findByIdAndRoomRecordId(currentId, head.roomRecordId())
            .orElseThrow(() -> new IllegalStateException("head가 없는 제안을 가리켜요: " + currentId));
    return new ProposalState.Waiting(
        current.getId(),
        current.getProposedBySide(),
        lines.sumAmount(currentId),
        current.isNoCost(),
        current.isExclude());
  }

  private AgendaHeadStore headOf(AgendaKind kind) {
    AgendaHeadStore store = heads.get(kind);
    if (store == null) {
      throw new IllegalStateException("이 안건의 head 저장소가 아직 없어요: " + kind);
    }
    return store;
  }

  /**
   * 제안 응답 요청은 제안이 아니라 안건을 가리킨다(05 {@code response_request} {@code PROPOSAL}). 연결·다시 공유 때 열 요청을 고르는
   * {@code ProposalAwaitingConfirm}도 같은 대상을 쓴다.
   */
  public static RequestTarget requestTarget(AgendaRef agenda) {
    TargetKind kind =
        switch (agenda.kind()) {
          case REPAIR_BURDEN -> TargetKind.REPAIR_CASE;
          case SETTLEMENT_ITEM -> TargetKind.SETTLEMENT_ITEM;
          case DEPOSIT -> TargetKind.SETTLEMENT;
        };
    return RequestTarget.of(kind, agenda.targetId());
  }

  /** 종류마다 구현은 하나다({@link AgendaHeadStore#kind}). 둘이면 어느 쪽에 쓸지 모르므로 뜰 때 막는다. */
  private static Map<AgendaKind, AgendaHeadStore> byKind(List<AgendaHeadStore> stores) {
    Map<AgendaKind, AgendaHeadStore> map = new EnumMap<>(AgendaKind.class);
    for (AgendaHeadStore store : stores) {
      if (map.putIfAbsent(store.kind(), store) != null) {
        throw new IllegalStateException("같은 안건 종류의 head 저장소가 둘이에요: " + store.kind());
      }
    }
    return map;
  }
}
