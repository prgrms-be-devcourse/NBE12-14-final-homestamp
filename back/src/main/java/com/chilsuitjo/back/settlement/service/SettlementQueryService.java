package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.AnswerPayload;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.correction.dto.CorrectionView;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.correction.rule.CorrectionTargetKind;
import com.chilsuitjo.back.correction.rule.CorrectionTransitions;
import com.chilsuitjo.back.correction.service.CorrectionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.ProposalBrief;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.service.ProposalService;
import com.chilsuitjo.back.settlement.dto.SettlementDetail;
import com.chilsuitjo.back.settlement.entity.Settlement;
import com.chilsuitjo.back.settlement.entity.SettlementItem;
import com.chilsuitjo.back.settlement.entity.SettlementTransfer;
import com.chilsuitjo.back.settlement.entity.SettlementTransferVersion;
import com.chilsuitjo.back.settlement.repository.SettlementItemRepository;
import com.chilsuitjo.back.settlement.repository.SettlementRepository;
import com.chilsuitjo.back.settlement.repository.SettlementStateStore;
import com.chilsuitjo.back.settlement.repository.SettlementTransferRepository;
import com.chilsuitjo.back.settlement.repository.SettlementTransferVersionRepository;
import com.chilsuitjo.back.settlement.repository.TransferStateStore;
import com.chilsuitjo.back.settlement.rule.RepairCandidates;
import com.chilsuitjo.back.settlement.rule.SettlementItemSource;
import com.chilsuitjo.back.settlement.rule.SettlementItemStatus;
import com.chilsuitjo.back.settlement.rule.SettlementSheet;
import com.chilsuitjo.back.settlement.rule.SettlementState;
import com.chilsuitjo.back.settlement.rule.SettlementTransitions;
import com.chilsuitjo.back.settlement.rule.TransferDirection;
import com.chilsuitjo.back.settlement.rule.TransferTransitions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 정산 조회(06 4-8, S-15). 아무것도 바꾸지 않는다. */
@Service
@RequiredArgsConstructor
public class SettlementQueryService {

  private final SettlementRepository settlements;
  private final SettlementTransferRepository transfers;
  private final SettlementTransferVersionRepository versions;
  private final TransferStateStore transferStore;
  private final RoomGateReader gates;
  private final CounterpartReader parties;
  private final WaitQuery waits;
  private final CorrectionReader correctionReader;
  private final SettlementStateStore settlementStore;
  private final SettlementTransitions rules;
  private final Clock clock;
  private final ActionReader actions;
  private final ProposalService proposals;
  private final SettlementItemRepository items;
  private final SettlementCandidateReader candidateReader;

  /**
   * 정산 화면(06 4-8 {@code GET /api/settlements/{id}}). 없는 정산·당사자가 아니면 {@code NOT_FOUND}다(ROOM-2a).
   */
  @Transactional(readOnly = true)
  public SettlementDetail detail(UUID settlementId, UUID memberId) {
    UUID roomRecordId =
        settlements
            .findRoomRecordIdById(settlementId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    Settlement row =
        settlements
            .findById(settlementId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    return detailOf(row, gate, memberId);
  }

  /**
   * 호실의 정산(06 4-8 {@code GET /api/rooms/{id}/settlement}). 화면이 호실에서 정산을 찾을 때와 {@code
   * SETTLEMENT_EXISTS} 뒤 "그쪽으로 열게요"(4-10)에 쓴다. 당사자가 아니거나 아직 열지 않았으면 {@code NOT_FOUND}다.
   */
  @Transactional(readOnly = true)
  public SettlementDetail ofRoom(UUID roomRecordId, UUID memberId) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    Settlement row =
        settlements
            .findByRoomRecordId(roomRecordId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    return detailOf(row, gate, memberId);
  }

  private SettlementDetail detailOf(Settlement row, RoomGate gate, UUID memberId) {
    PartySide viewer = gate.side();
    int unanswered = waits.awaiting(row.getRoomRecordId(), viewer).size();
    Instant cutoff = sharingCutoff(parties.read(row.getRoomRecordId(), viewer));
    List<SettlementTransfer> shown =
        transfers.findBySettlementIdOrderByCreatedAtAscIdAsc(row.getId()).stream()
            .filter(t -> visible(t, viewer, cutoff))
            .toList();
    Map<UUID, List<SettlementTransferVersion>> byId = versionsOf(shown, cutoff);
    Map<UUID, List<ActionEntry>> responses =
        cutoff == null ? Map.of() : responsesIn(row.getRoomRecordId());
    boolean canAnswer = gate.rejection(ActionType.RESPOND_TRANSFER).isEmpty();
    boolean canCorrect = gate.rejection(ActionType.CORRECT).isEmpty();
    CorrectionButtons fixButtons =
        new CorrectionButtons(
            gate.rejection(ActionType.RESPOND_CORRECTION).isEmpty(),
            gate.rejection(ActionType.WITHDRAW_CORRECTION).isEmpty(),
            gate.rejection(ActionType.RESUBMIT_CORRECTION).isEmpty());
    List<SettlementDetail.Transfer> views = new ArrayList<>();
    for (SettlementTransfer t : shown) {
      views.add(view(t, byId, viewer, cutoff, responses, canAnswer, canCorrect, fixButtons));
    }
    List<String> actions = new ArrayList<>();
    if (gate.rejection(ActionType.RECORD_TRANSFER).isEmpty()) {
      actions.add("transfers");
    }
    SettlementDetail.Deposit deposit = depositOf(row, gate, cutoff);
    // 보증금 적기는 답 기다리는 금액이 없거나 내가 적은 금액일 때([바꾸기])만. 상대가 적은 금액이 기다리면 INVALID_STATE(역제안 없음)
    boolean depositOpen =
        row.getCurrentDepositProposalId() == null
            || (deposit.waiting() != null && deposit.waiting().proposedBySide() == viewer);
    if (depositOpen && gate.rejection(ActionType.PROPOSE).isEmpty()) {
      actions.add("deposit-proposals");
    }
    // 항목 넣기는 실제 요청과 같은 판단(ADD_SETTLEMENT_ITEM과 첫 PROPOSE 둘 다)
    if (gate.rejection(ActionType.ADD_SETTLEMENT_ITEM).isEmpty()
        && gate.rejection(ActionType.PROPOSE).isEmpty()) {
      actions.add("items");
    }
    List<SettlementDetail.Item> itemViews = new ArrayList<>();
    for (SettlementItem item : items.findBySettlementIdOrderByCreatedAtAscIdAsc(row.getId())) {
      itemViews.add(itemOf(item, gate, cutoff));
    }
    List<RepairCandidates.Candidate> candidates =
        candidateReader.all(row.getRoomRecordId(), memberId);
    Set<UUID> undecidedRepairs =
        candidates.stream()
            .filter(RepairCandidates.Undecided.class::isInstance)
            .map(RepairCandidates.Candidate::repairCaseId)
            .collect(Collectors.toSet());
    SettlementSheet.Sheet sheet =
        SettlementSheet.of(
            new SettlementSheet.Deposit(
                deposit.agreedAmount(),
                deposit.waiting() == null ? null : deposit.waiting().amount()),
            itemViews.stream().map(v -> sheetItem(v, undecidedRepairs)).toList(),
            candidates);
    // 끝내기 버튼은 실제 요청과 같은 판단이다(06 4-0): 호실 단위 거절은 RoomGate, 정산 규칙은 SettlementTransitions
    SettlementState state = settlementStore.current(row, viewer);
    if (gate.rejection(ActionType.PROPOSE_FINISH).isEmpty()
        && rules.proposeBlocked(state, viewer, clock.instant()) == null) {
      actions.add("finish");
    }
    if (gate.rejection(ActionType.CONFIRM_FINISH).isEmpty()
        && SettlementTransitions.canAnswer(state, viewer)) {
      actions.add("finish-confirm");
      actions.add("finish-not-yet");
    }
    if (gate.rejection(ActionType.FINISH_ALONE).isEmpty()
        && SettlementTransitions.aloneBlocked(state, viewer) == null) {
      actions.add("finish-alone");
    }
    return new SettlementDetail(
        row.getId(),
        row.getRoomRecordId(),
        viewer,
        row.getDepositStatus(),
        deposit,
        List.copyOf(itemViews),
        sheet.candidates().stream()
            .map(c -> new SettlementDetail.Candidate(c.repairCaseId(), c.kind(), c.amount()))
            .toList(),
        new SettlementDetail.Sheet(
            idsOf(sheet.agreed()),
            idsOf(sheet.pending()),
            sheet.undecidedRepairs(),
            idsOf(sheet.dispute()),
            sheet.calculatedAmount(),
            sheet.referenceAmount(),
            sheet.openDeduct(),
            sheet.openAdd()),
        row.getSnapshotNo(),
        row.getCreatedAt(),
        state.settled(),
        state.finishRequestedBy(),
        unanswered,
        List.copyOf(views),
        confirmedTotal(views, TransferDirection.REFUND),
        confirmedTotal(views, TransferDirection.EXTRA),
        List.copyOf(actions));
  }

  /**
   * 화면 항목을 세 칸 계산의 입력으로. 정해지지 않은 금액은 기다리는 금액 안, 없으면 마지막 금액 안이다(이견 뒤 "무엇에 이견인지"와 같은 안). 빼기 안은 금액이 없어
   * 세지 않는다. 수리 건 돈이 다시 정해지지 않아 합의가 풀린 수리 건 출처 항목(기다리는 안 없음, SET-2c)은 금액 미정이라 마지막 안의 금액을 세지 않는다.
   *
   * @param undecidedRepairs 돈이 정해지지 않은 수리 건
   */
  static SettlementSheet.Item sheetItem(SettlementDetail.Item view, Set<UUID> undecidedRepairs) {
    if (view.status() == SettlementItemStatus.EXCLUDED) {
      // 제외된 항목의 합의는 빼기 안이라 금액 줄이 없다. 어느 칸에도 들지 않는다
      return new SettlementSheet.Item(view.id(), view.repairCaseId(), view.status(), null, null);
    }
    SettlementDetail.ItemTerms open = null;
    if (view.waiting() != null && !view.waiting().exclude()) {
      open = view.waiting().terms();
    } else if (view.waiting() == null
        && view.last() != null
        && !view.last().exclude()
        && !undecidedRepairs.contains(view.repairCaseId())) {
      open = view.last().terms();
    }
    return new SettlementSheet.Item(
        view.id(), view.repairCaseId(), view.status(), lineOf(view.agreed()), lineOf(open));
  }

  private static MoneyLine lineOf(SettlementDetail.ItemTerms terms) {
    return terms == null ? null : new MoneyLine(terms.direction(), null, terms.amount());
  }

  private static List<UUID> idsOf(List<SettlementSheet.Item> list) {
    return list.stream().map(SettlementSheet.Item::id).toList();
  }

  /**
   * 정산 항목 하나(SET-2). 합의·기다리는 안은 head가 가리키는 안에서 읽는다. 공유를 그만둔 뒤에는 그 시각 뒤에 상대가 낸 기다리는 안을 보이지 않는다(보증금과
   * 같은 기준·같은 한계). 제외된 항목은 제안을 받지 않는다. 직접 입력 항목의 상대 안이 보이고 기다리면 금액 역제안을 할 수 있다.
   */
  private SettlementDetail.Item itemOf(SettlementItem item, RoomGate gate, Instant cutoff) {
    PartySide viewer = gate.side();
    UUID room = item.getRoomRecordId();
    SettlementDetail.ItemTerms agreed =
        item.getAgreedProposalId() == null
            ? null
            : termsOf(briefOf(room, item.getAgreedProposalId()));
    SettlementDetail.ItemWaiting waiting = null;
    ProposalBrief current =
        item.getCurrentProposalId() == null ? null : briefOf(room, item.getCurrentProposalId());
    if (current != null
        && (current.proposedBy() == viewer
            || cutoff == null
            || !current.createdAt().isAfter(cutoff))) {
      List<String> answers = new ArrayList<>();
      if (current.proposedBy() != viewer && gate.rejection(ActionType.AGREE).isEmpty()) {
        answers.add("agree");
        answers.add("dispute");
      }
      // 합의 없는 정산 항목 안은 거두지 못한다(ProposalTransitions.withdraw, decisions 2026-11-30)
      if (current.proposedBy() == viewer
          && item.getAgreedProposalId() != null
          && gate.rejection(ActionType.WITHDRAW).isEmpty()) {
        answers.add("withdraw");
      }
      waiting =
          new SettlementDetail.ItemWaiting(
              current.id(),
              current.exclude(),
              termsOf(current),
              current.proposedBy(),
              current.createdAt(),
              current.disputeReason(),
              List.copyOf(answers));
    }
    SettlementDetail.ItemProposal last =
        agreed == null && waiting == null ? lastOf(item, viewer, cutoff) : null;
    List<String> actions = new ArrayList<>();
    boolean open =
        item.getStatus() != SettlementItemStatus.EXCLUDED
            && (current == null || current.proposedBy() == viewer)
            && gate.rejection(ActionType.PROPOSE).isEmpty();
    if (open) {
      actions.add("exclude");
    }
    boolean canCounter =
        item.getStatus() != SettlementItemStatus.EXCLUDED
            && waiting != null
            && current.proposedBy() != viewer
            && gate.rejection(ActionType.COUNTER).isEmpty();
    if (item.getSource() == SettlementItemSource.MANUAL && (open || canCounter)) {
      actions.add("proposals");
    }
    return new SettlementDetail.Item(
        item.getId(),
        item.getSource(),
        item.getRepairCaseId(),
        item.getCategory(),
        item.getStatus(),
        item.getCreatedAt(),
        agreed,
        waiting,
        last,
        List.copyOf(actions));
  }

  /**
   * 보는 사람에게 보이는 마지막 안(내가 낸 안이거나 공유를 그만둔 시각까지 낸 안). 항목은 첫 안과 함께 생기므로 보통 하나는 있다. 상대가 그 시각 뒤에 넣은 항목이면
   * 보이는 안이 없을 수 있다.
   */
  private SettlementDetail.ItemProposal lastOf(
      SettlementItem item, PartySide viewer, Instant cutoff) {
    List<ProposalBrief> all =
        proposals.briefs(
            item.getRoomRecordId(), new AgendaRef(AgendaKind.SETTLEMENT_ITEM, item.getId()));
    for (int i = all.size() - 1; i >= 0; i--) {
      ProposalBrief brief = all.get(i);
      if (brief.proposedBy() == viewer || cutoff == null || !brief.createdAt().isAfter(cutoff)) {
        return new SettlementDetail.ItemProposal(
            brief.id(), brief.exclude(), termsOf(brief), brief.proposedBy(), brief.createdAt());
      }
    }
    return null;
  }

  private ProposalBrief briefOf(UUID roomRecordId, UUID proposalId) {
    return proposals
        .brief(roomRecordId, proposalId)
        .orElseThrow(() -> new IllegalStateException("head가 가리키는 안이 없어요: " + proposalId));
  }

  private static SettlementDetail.ItemTerms termsOf(ProposalBrief brief) {
    return new SettlementDetail.ItemTerms(brief.lineKind(), brief.total(), brief.reason());
  }

  /**
   * 보증금 칸(SET-1). 금액은 head가 가리키는 안에서 읽는다({@code settlement → proposal}). 공유를 그만둔 뒤에는 그 시각 뒤에 상대가 적은
   * 금액을 보이지 않는다(불변식 18). 그 시각 뒤의 상대 답으로 바뀐 상태·합의를 그 시각으로 되돌리지는 않는다(보증금 상태 칸과 같은 한계).
   */
  private SettlementDetail.Deposit depositOf(Settlement row, RoomGate gate, Instant cutoff) {
    PartySide viewer = gate.side();
    Long agreed =
        row.getAgreedDepositProposalId() == null
            ? null
            : proposals
                .brief(row.getRoomRecordId(), row.getAgreedDepositProposalId())
                .map(ProposalBrief::total)
                .orElseThrow(() ->
                    new IllegalStateException(
                        "합의한 보증금 안이 없어요: " + row.getAgreedDepositProposalId()));
    SettlementDetail.DepositWaiting waiting = null;
    if (row.getCurrentDepositProposalId() != null) {
      ProposalBrief brief =
          proposals
              .brief(row.getRoomRecordId(), row.getCurrentDepositProposalId())
              .orElseThrow(() ->
                  new IllegalStateException(
                      "기다리는 보증금 안이 없어요: " + row.getCurrentDepositProposalId()));
      boolean shown =
          brief.proposedBy() == viewer || cutoff == null || !brief.createdAt().isAfter(cutoff);
      if (shown) {
        List<String> answers = new ArrayList<>();
        if (brief.proposedBy() != viewer && gate.rejection(ActionType.AGREE).isEmpty()) {
          answers.add("agree");
          answers.add("dispute");
        }
        waiting =
            new SettlementDetail.DepositWaiting(
                brief.id(),
                brief.total(),
                brief.proposedBy(),
                brief.createdAt(),
                List.copyOf(answers));
      }
    }
    return new SettlementDetail.Deposit(agreed, waiting);
  }

  private SettlementDetail.Transfer view(
      SettlementTransfer t,
      Map<UUID, List<SettlementTransferVersion>> byTransfer,
      PartySide viewer,
      Instant cutoff,
      Map<UUID, List<ActionEntry>> responses,
      boolean canAnswer,
      boolean canCorrect,
      CorrectionButtons fixButtons) {
    // 지금 판·도장 판도 공유를 그만둔 시각까지와 보는 사람 자신이 만든 것만 보인다(불변식 18)
    VersionSight seen =
        versionSight(t, byTransfer.getOrDefault(t.getId(), List.of()), viewer, cutoff);
    SettlementTransferVersion current = seen.current();
    // 내 기록에 상대가 단 응답은 공유를 그만둔 시각까지의 마지막 응답만 보인다(맞아요·보류·이견 모두, 불변식 18)
    AckState response =
        t.getRecordedBySide() == viewer && cutoff != null
            ? answerAsOf(responses.getOrDefault(t.getId(), List.of()), cutoff)
            : AckState.valueOf(t.getResponse().name());
    boolean confirmShown = seen.confirmed() != null && response == AckState.ACK;
    SettlementTransferVersion confirmed = confirmShown ? seen.confirmed() : null;
    List<String> actions = new ArrayList<>();
    if (canAnswer && TransferTransitions.canRespond(transferStore.current(t), viewer)) {
      actions.add("respond");
    }
    if (canCorrect && t.getRecordedBySide() == viewer) {
      actions.add("corrections");
    }
    // 고친 내용: 내가 고친 것은 늘, 상대가 고친 것은 공유를 그만둔 시각까지 보인다(불변식 18)
    List<CorrectionView> all =
        correctionReader.findByRecord(CorrectionTargetKind.SETTLEMENT_TRANSFER, t.getId());
    Set<UUID> canResubmit = resubmittable(t, all, viewer, fixButtons);
    List<SettlementDetail.TransferCorrection> pending =
        all.stream()
            .filter(c ->
                c.requestedBySide() == viewer || cutoff == null || !c.createdAt().isAfter(cutoff))
            .map(c ->
                SettlementDetail.TransferCorrection.of(
                    correctionAsOf(c, viewer, cutoff),
                    correctionActions(c, viewer, fixButtons, canResubmit)))
            .toList();
    return new SettlementDetail.Transfer(
        t.getId(),
        t.getDirection(),
        t.getRecordedBySide(),
        current.getAmount(),
        current.getPaidOn(),
        current.getNo(),
        response,
        confirmed == null ? null : confirmed.getAmount(),
        t.getSameAsTransferId(),
        confirmShown ? t.getReceiptConfirmedAt() : null,
        t.getCreatedAt(),
        pending,
        List.copyOf(actions));
  }

  /** 고친 내용 버튼마다 호실 단위로 막히지 않았는지({@code RoomGate.rejection}). 송금마다 다시 묻지 않게 한 번 센다. */
  private record CorrectionButtons(boolean respond, boolean withdraw, boolean resubmit) {}

  /**
   * 고친 내용 하나에 지금 누를 수 있는 행동(06 4-8, 03 G). 수리 지불의 고친 내용({@code RepairCorrectionsReader})과 같은 판단이다:
   * 응답은 고친 측의 반대 측, 거두기는 고친 측이 기다릴 때, 다시 요청은 거절된 마지막 것이고 간격이 지났을 때. 판단은 실제 요청과 같게 저장된 상태로 한다.
   */
  private static List<String> correctionActions(
      CorrectionView view, PartySide viewer, CorrectionButtons buttons, Set<UUID> canResubmit) {
    List<String> result = new ArrayList<>();
    if (buttons.respond()
        && CorrectionTransitions.canRespond(view.status(), view.requestedBySide(), viewer)) {
      result.add("respond");
    }
    if (buttons.withdraw()
        && CorrectionTransitions.canWithdraw(view.status(), view.requestedBySide(), viewer)) {
      result.add("withdraw");
    }
    if (canResubmit.contains(view.id())) {
      result.add("resubmit");
    }
    return result;
  }

  /**
   * 다시 요청할 수 있는 고친 내용. 송금에는 보충이 없어 다시 요청 간격은 고친 내용의 다시 요청만 센다({@code
   * SettlementTransferCorrectable}).
   */
  private Set<UUID> resubmittable(
      SettlementTransfer t, List<CorrectionView> all, PartySide viewer, CorrectionButtons buttons) {
    if (!buttons.resubmit()
        || all.stream().noneMatch(v -> v.status() == CorrectionStatus.REJECTED)) {
      return Set.of();
    }
    return correctionReader.resubmittable(
        t.getRoomRecordId(),
        all,
        viewer,
        correctionReader.lastResubmitAt(CorrectionTargetKind.SETTLEMENT_TRANSFER, t.getId()),
        clock.instant());
  }

  /**
   * 송금 합계: 상대가 확인한 판만 더한다. 같은 송금으로 묶인 기록(보낸 쪽 기록과 받은 쪽의 [받았어요(혼자)])은 한 번만 세고, 둘 다 확인됐으면 받은 쪽이 적은 실제
   * 받은 금액을 쓴다(03 J, 06 SET-4e).
   */
  static long confirmedTotal(List<SettlementDetail.Transfer> views, TransferDirection direction) {
    Map<UUID, List<SettlementDetail.Transfer>> groups = new LinkedHashMap<>();
    for (SettlementDetail.Transfer t : views) {
      if (t.direction() != direction || t.confirmedAmount() == null) {
        continue;
      }
      UUID root = t.sameAsTransferId() == null ? t.id() : t.sameAsTransferId();
      groups.computeIfAbsent(root, key -> new ArrayList<>()).add(t);
    }
    long total = 0;
    for (List<SettlementDetail.Transfer> group : groups.values()) {
      Optional<SettlementDetail.Transfer> received =
          group.stream()
              .filter(t -> t.sameAsTransferId() != null)
              .max(Comparator.comparing(SettlementDetail.Transfer::createdAt));
      total += received.orElse(group.get(0)).confirmedAmount();
    }
    return total;
  }

  /** 송금마다 읽을 판(번호 순). 보이는 범위를 고정하지 않았으면 지금 판·도장 판만, 고정했으면 그 시각의 판을 고를 수 있게 모든 판을 읽는다. */
  private Map<UUID, List<SettlementTransferVersion>> versionsOf(
      List<SettlementTransfer> shown, Instant cutoff) {
    if (shown.isEmpty()) {
      return Map.of();
    }
    List<SettlementTransferVersion> loaded;
    if (cutoff == null) {
      Set<UUID> ids = new HashSet<>();
      for (SettlementTransfer t : shown) {
        ids.add(t.getCurrentVersionId());
        if (t.getConfirmedVersionId() != null) {
          ids.add(t.getConfirmedVersionId());
        }
      }
      loaded = versions.findAllById(ids);
    } else {
      loaded =
          versions.findBySettlementTransferIdInOrderBySettlementTransferIdAscNoAsc(
              shown.stream().map(SettlementTransfer::getId).toList());
    }
    return loaded.stream()
        .sorted(Comparator.comparingInt(SettlementTransferVersion::getNo))
        .collect(
            Collectors.groupingBy(
                SettlementTransferVersion::getSettlementTransferId,
                LinkedHashMap::new,
                Collectors.toList()));
  }

  /** 보는 사람에게 보이는 지금 판과 도장 판. 도장이 보이지 않으면 {@code confirmed}는 null이다. */
  record VersionSight(SettlementTransferVersion current, SettlementTransferVersion confirmed) {}

  /**
   * 보는 사람에게 보이는 판(불변식 18, 점검의 {@code InspectionSight.items}와 같은 원칙). 고정하지 않았으면 지금 판·도장 판이다.
   *
   * <p>고정했으면 그 시각까지 만든 판과 보는 사람 자신이 만든 판만 보인다. 송금 판은 첫 수령 확인({@code receipt_confirmed_at}) 전에는 기록한
   * 측이 만들고(첫 판·도장 전 고치기, SET-4c), 그 뒤에는 상대가 고친 내용을 확인할 때 생긴다(SET-4d). 도장은 늘 기록하지 않은 측이 찍는다: 첫 수령 확인
   * 때 그때의 지금 판에, 그 뒤에는 확인으로 생긴 판에. 그래서 공유를 그만두기 전에 요청한 고친 내용을 상대가 그 뒤 확인해도 그만둔 사람에게는 고치기 전 금액과 도장이
   * 보인다(#451 리뷰).
   */
  static VersionSight versionSight(
      SettlementTransfer t, List<SettlementTransferVersion> all, PartySide viewer, Instant cutoff) {
    if (cutoff == null) {
      return new VersionSight(
          find(all, t.getCurrentVersionId()),
          t.getConfirmedVersionId() == null ? null : find(all, t.getConfirmedVersionId()));
    }
    Instant ackAt = t.getReceiptConfirmedAt();
    boolean viewerRecorded = t.getRecordedBySide() == viewer;
    SettlementTransferVersion current = null;
    for (SettlementTransferVersion v : all) {
      boolean byAnswerer = ackAt != null && v.getCreatedAt().isAfter(ackAt);
      boolean own = byAnswerer != viewerRecorded;
      if (!v.getCreatedAt().isAfter(cutoff) || own) {
        current = v;
      }
    }
    if (current == null) {
      throw new IllegalStateException("이 사람에게 보이는 송금 판이 없어요: " + t.getId());
    }
    if (t.getConfirmedVersionId() == null) {
      return new VersionSight(current, null);
    }
    if (!viewerRecorded) {
      // 도장은 보는 사람 자신이 찍었다
      return new VersionSight(current, find(all, t.getConfirmedVersionId()));
    }
    if (ackAt.isAfter(cutoff)) {
      return new VersionSight(current, null);
    }
    // 첫 수령 확인이 고정 시각 전이면 그때 도장 판은 고정 시각까지 만든 판 가운데 마지막 것이다
    // (확인 때의 지금 판이거나, 그 뒤 고정 시각까지 확인으로 생긴 판)
    SettlementTransferVersion confirmed = null;
    for (SettlementTransferVersion v : all) {
      if (!v.getCreatedAt().isAfter(cutoff)) {
        confirmed = v;
      }
    }
    return new VersionSight(current, confirmed);
  }

  private static SettlementTransferVersion find(List<SettlementTransferVersion> all, UUID id) {
    return all.stream()
        .filter(v -> v.getId().equals(id))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("송금 판이 없어요: " + id));
  }

  /**
   * 보는 사람에게 보이는 고친 내용(불변식 18). 고정했으면 그 시각까지의 응답과 보는 사람 자신의 응답 중 마지막으로 상태를 다시 본다(수리 건 {@code
   * RepairQueryService.shownAnswer}와 같은 방법: 맞아요 → 확인됨, 보류·이견 → 거절, 없음 → 기다림). 그 뒤 상대가 남긴 응답이 없으면
   * 그대로다.
   */
  static CorrectionView correctionAsOf(CorrectionView view, PartySide viewer, Instant cutoff) {
    if (cutoff == null) {
      return view;
    }
    List<CorrectionView.Response> seen = new ArrayList<>();
    boolean hidden = false;
    for (CorrectionView.Response r : view.responses()) {
      if (!r.at().isAfter(cutoff) || r.side() == viewer) {
        seen.add(r);
      } else {
        hidden = true;
      }
    }
    if (!hidden) {
      return view;
    }
    CorrectionView.Response last = seen.isEmpty() ? null : seen.get(seen.size() - 1);
    CorrectionStatus status =
        last == null
            ? CorrectionStatus.WAITING
            : last.answer() == AckState.ACK ? CorrectionStatus.ACCEPTED : CorrectionStatus.REJECTED;
    return new CorrectionView(
        view.id(),
        view.field(),
        view.newValue(),
        view.requestedBySide(),
        view.reason(),
        status,
        last == null ? AckState.PENDING : last.answer(),
        last == null ? null : last.reason(),
        last == null ? null : last.at(),
        view.closedReason(),
        view.createdAt(),
        seen);
  }

  /** 호실의 송금 응답 행동을 송금마다 시각 순으로(행동 기록이 원본). 공유 중단 제한이 살아 있을 때만 읽는다. */
  private Map<UUID, List<ActionEntry>> responsesIn(UUID roomRecordId) {
    Map<UUID, List<ActionEntry>> byTransfer = new LinkedHashMap<>();
    for (ActionEntry entry : actions.findByRoom(roomRecordId)) {
      if (entry.type() == ActionType.RESPOND_TRANSFER && entry.target() != null) {
        byTransfer.computeIfAbsent(entry.target().id(), key -> new ArrayList<>()).add(entry);
      }
    }
    byTransfer.values().forEach(list -> list.sort(Comparator.comparing(ActionEntry::roomSeq)));
    return byTransfer;
  }

  /** 그 시각까지의 마지막 응답. 없으면 확인 기다림이다. */
  static AckState answerAsOf(List<ActionEntry> responses, Instant cutoff) {
    AckState shown = AckState.PENDING;
    for (ActionEntry entry : responses) {
      if (!entry.createdAt().isAfter(cutoff)) {
        shown = AckState.valueOf(entry.payloadAs(AnswerPayload.class).answer().name());
      }
    }
    return shown;
  }

  /** 공유를 그만둔 시각 뒤 상대가 남긴 송금은 보이지 않는다(불변식 18). 내 기록은 늘 보인다. */
  private static boolean visible(SettlementTransfer t, PartySide viewer, Instant cutoff) {
    return t.getRecordedBySide() == viewer || cutoff == null || !t.getCreatedAt().isAfter(cutoff);
  }

  /**
   * 보이는 범위를 고정하는 시각(03 6-6 9번, 불변식 18). 제한이 살아 있는 공유 중단 시각 중 이른 것이고, 없으면 null이다(점검의 {@code
   * InspectionSight.sharingCutoff}와 같은 기준).
   */
  private static Instant sharingCutoff(RoomParties room) {
    Instant cutoff = null;
    if (room.mySharingStoppedApplies()) {
      cutoff = room.mine().sharingStoppedAt();
    }
    if (room.counterpartSharingStoppedApplies()) {
      Instant other = room.counterpart().sharingStoppedAt();
      cutoff = cutoff == null || other.isBefore(cutoff) ? other : cutoff;
    }
    return cutoff;
  }
}
