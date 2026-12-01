package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.dto.SupplementView;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.SupplementReader;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.correction.rule.CorrectionTargetKind;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.payment.dto.PaymentView;
import com.chilsuitjo.back.payment.dto.PaymentsSeen;
import com.chilsuitjo.back.payment.rule.ConfirmStrength;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.payment.service.PaymentDetailReader;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.rule.PhotoTargetType;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.proposal.dto.AgendaHead;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.ProposalView;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.service.ProposalService;
import com.chilsuitjo.back.repair.dto.RepairCaseDetail;
import com.chilsuitjo.back.repair.entity.RepairCase;
import com.chilsuitjo.back.repair.repository.RepairAgendaHeadStore;
import com.chilsuitjo.back.repair.rule.MoneyStatus;
import com.chilsuitjo.back.repair.rule.RepairSight;
import com.chilsuitjo.back.room.dto.RoomAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 수리 건 상세의 돈 영역(06 4-6 {@code money}, S-13, #545). 지불은 payment가, 부담 안은 돈 안건 장치(proposal)가 주고 여기서
 * 조립한다({@code repair → payment}·{@code repair → proposal}, 09 3장). 읽기만 하고 {@link
 * RepairQueryService#detail}의 읽기 트랜잭션 안에서 돈다.
 *
 * <p>보이는 범위는 상세의 다른 영역과 같은 {@link RepairSight}다. 공유를 그만둔 뒤({@code asOf})에는 상태와 안들을 보이는 제안 행동과 지불
 * [맞아요]로 다시 쌓은 head({@code ProposalService.headAsSeen})에서 함께 꺼내 같은 시점을 가리키게 하고(금액이 바뀌어 풀린 합의도 풀린
 * 채로), 지불의 응답도 보이는 응답으로 다시 정한다. 그 밖에는 지금 head와 지금 응답이다(상대가 탈퇴했으면 중단 동안 탈퇴자가 남긴 지불만 가리고, 안은 지금 head
 * 그대로, 상세 Javadoc).
 *
 * <p>버튼은 실제 요청과 같은 판단으로 <b>지금 상태</b>로 계산한다(06 4-0, decisions 2026-11-24): 제안·동의·이견·거둠은 돈 안건
 * 규칙({@code ProposalService.availableActions}, 합이 기준 금액과 맞지 않는 안에는 동의가 없음)에 호실 단위 거절({@code
 * RoomGate.rejection})을 더해 거르고, 기다리는 안의 답·거둠은 그 안이 지금 기다리는 안일 때만 준다. 지불 응답은 {@code
 * AnswerSupport.canAnswer}.
 */
@Component
@RequiredArgsConstructor
class RepairMoneyReader {

  static final String PAYMENTS = "payments";
  static final String PROPOSALS = "proposals";
  static final String RESPOND = "respond";
  static final String AGREE = "agree";
  static final String DISPUTE = "dispute";
  static final String WITHDRAW = "withdraw";
  private static final String SUPPLEMENT = "supplement";
  private static final String CORRECTIONS = "corrections";
  private static final String ACCEPT_ALL = "accept-all";

  private final ProposalService proposals;
  private final PaymentDetailReader payments;
  private final PhotoService photos;
  private final RepairCorrectionsReader correctionsReader;
  private final SupplementReader supplementReader;

  /**
   * 보는 사람에게 보이는 돈 영역.
   *
   * @param row 수리 건
   * @param gate 보는 사람의 호실 단위 판단
   * @param sight 보이는 범위
   * @param current 지금(다시 계산하지 않을 때 보이는) 부담 상태
   * @param viewer 사진 창구에 넘길 보는 사람의 권한
   */
  RepairCaseDetail.Money read(
      RepairCase row, RoomGate gate, RepairSight sight, MoneyStatus current, RoomAccess viewer) {
    PartySide side = gate.side();
    UUID room = row.getRoomRecordId();
    AgendaRef agenda = new AgendaRef(AgendaKind.REPAIR_BURDEN, row.getId());
    boolean recount = sight.asOf() != null;
    MoneyStatus status = current;
    AgendaHead head;
    if (recount) {
      head =
          proposals.headAsSeen(
              room,
              agenda,
              sight::sees,
              RepairProposalTotals.fromPayments(
                  payments.confirmedTotalsAsSeen(room, row.getId(), sight::sees)));
      status = RepairAgendaHeadStore.toMoneyStatus(head.status());
    } else {
      head = proposals.currentHead(room, agenda, sight::sees);
    }
    // 정산이 끝나면 기다리던 안은 닫혀(closeAllInRoom) 다시 계산한 안도 기다리지 않는다. 남은 합의 대기는 미정으로 보인다
    UUID currentId = gate.settled() ? null : head.currentProposalId();
    UUID agreedId = head.agreedProposalId();
    status = status.forDisplay(gate.settled());
    List<ProposalView> all = proposals.views(room, agenda);
    Map<UUID, ProposalView> byId =
        all.stream().collect(Collectors.toMap(ProposalView::id, Function.identity()));
    ProposalView realWaiting =
        row.getCurrentProposalId() == null ? null : byId.get(row.getCurrentProposalId());

    // 버튼은 실제 요청과 같은 규칙(합계 검사 포함)을 지금 상태로 보고, 호실 단위 거절로 한 번 더 거른다
    List<ActionType> allowed =
        proposals.availableActions(room, agenda, side).stream()
            .filter(type -> gate.rejection(type).isEmpty())
            .toList();

    RepairCaseDetail.ProposalTerms agreed = agreedId == null ? null : terms(view(byId, agreedId));
    RepairCaseDetail.ProposalTerms previousAgreed =
        head.previousAgreedProposalId() == null
            ? null
            : terms(view(byId, head.previousAgreedProposalId()));
    RepairCaseDetail.ProposalDispute dispute =
        head.dispute() == null
            ? null
            : new RepairCaseDetail.ProposalDispute(
                terms(view(byId, head.dispute().proposalId())),
                head.dispute().reason(),
                head.dispute().at());
    RepairCaseDetail.ProposalWaiting waiting =
        currentId == null ? null : waiting(view(byId, currentId), realWaiting, allowed);
    RepairCaseDetail.ProposalTerms last =
        agreed == null && waiting == null ? lastSeen(all, sight) : null;

    PaymentsSeen seen = payments.asSeen(room, row.getId(), side, sight::sees, recount);
    List<RepairCaseDetail.Payment> paymentViews = paymentsOf(seen.payments(), gate, sight, viewer);

    List<String> actions = new ArrayList<>();
    if (side != null && gate.rejection(ActionType.RECORD_PAYMENT).isEmpty()) {
      actions.add(PAYMENTS);
    }
    boolean canCounter =
        allowed.contains(ActionType.COUNTER)
            && realWaiting != null
            && realWaiting.id().equals(currentId);
    if (allowed.contains(ActionType.PROPOSE) || canCounter) {
      actions.add(PROPOSALS);
    }
    return new RepairCaseDetail.Money(
        status,
        seen.confirmedTotal(),
        seen.pendingTotal(),
        paymentViews,
        agreed,
        previousAgreed,
        waiting,
        last,
        dispute,
        List.copyOf(actions));
  }

  /**
   * 기다리는 안. 답·거둠 버튼은 보이는 안이 지금 기다리는 안일 때만 준다(다시 계산한 안은 지금 누를 수 없을 수 있음). 어느 버튼인지는 {@code
   * allowed}(실제 요청과 같은 규칙, 합이 맞지 않는 안에는 동의가 없음)가 정한다.
   */
  private static RepairCaseDetail.ProposalWaiting waiting(
      ProposalView shown, ProposalView real, List<ActionType> allowed) {
    List<String> answers = new ArrayList<>();
    if (real != null && real.id().equals(shown.id())) {
      if (allowed.contains(ActionType.AGREE)) {
        answers.add(AGREE);
      }
      if (allowed.contains(ActionType.DISPUTE_PROPOSAL)) {
        answers.add(DISPUTE);
      }
      if (allowed.contains(ActionType.WITHDRAW)) {
        answers.add(WITHDRAW);
      }
    }
    return new RepairCaseDetail.ProposalWaiting(
        shown.id(),
        shown.lines(),
        shown.noCost(),
        shown.proposedBy(),
        shown.createdAt(),
        shown.round(),
        shown.disputeReason(),
        List.copyOf(answers));
  }

  /** 보이는 마지막 안(내가 낸 안이거나 보이는 범위 안에서 낸 안). 보이는 안이 없으면 null. */
  private static RepairCaseDetail.ProposalTerms lastSeen(
      List<ProposalView> all, RepairSight sight) {
    for (int i = all.size() - 1; i >= 0; i--) {
      ProposalView view = all.get(i);
      if (sight.sees(view.proposedBy(), view.createdAt())) {
        return terms(view);
      }
    }
    return null;
  }

  private List<RepairCaseDetail.Payment> paymentsOf(
      List<PaymentView> views, RoomGate gate, RepairSight sight, RoomAccess viewer) {
    if (views.isEmpty()) {
      return List.of();
    }
    List<PhotoTarget> targets =
        views.stream()
            .<PhotoTarget>map(v -> new PhotoTarget.Ref(PhotoTargetType.PAYMENT, v.id()))
            .toList();
    Map<PhotoTarget, List<PhotoCard>> cards = photos.cards(viewer, targets);
    // 보충 설명은 그 보충 행동과 같은 경계로 거른다(06 4-6 payments[].supplements, #728)
    Map<UUID, List<SupplementView>> supplements =
        supplementReader.read(
            gate.roomRecordId(),
            TargetKind.PAYMENT,
            views.stream().map(PaymentView::id).toList(),
            sight::sees);
    boolean canRespond = gate.rejection(ActionType.RESPOND_AMOUNT).isEmpty();
    List<RepairCaseDetail.Payment> result = new ArrayList<>();
    for (PaymentView v : views) {
      List<PhotoCard> evidence =
          cards.getOrDefault(new PhotoTarget.Ref(PhotoTargetType.PAYMENT, v.id()), List.of());
      List<RepairCaseDetail.Correction> corrections =
          correctionsReader.read(
              CorrectionTargetKind.PAYMENT,
              v.id(),
              false,
              () -> payments.lastRerequestAt(v.id()),
              gate,
              sight,
              viewer);
      List<String> buttons = new ArrayList<>();
      if (canRespond && v.respondable()) {
        buttons.add(RESPOND);
      }
      if (gate.side() == v.recordedBy()) {
        if (gate.rejection(ActionType.CORRECT).isEmpty()) {
          buttons.add(CORRECTIONS);
        }
        if (gate.rejection(ActionType.SUPPLEMENT_PAYMENT).isEmpty()
            && payments.canSupplement(gate.roomRecordId(), v, gate.side())) {
          buttons.add(SUPPLEMENT);
        }
      }
      if (corrections.stream()
          .anyMatch(c ->
              c.status() == CorrectionStatus.WAITING && c.availableActions().contains(RESPOND))) {
        buttons.add(ACCEPT_ALL);
      }
      result.add(
          new RepairCaseDetail.Payment(
              v.id(),
              new RepairCaseDetail.PaymentParty(v.payerKind().name(), v.payerLabel()),
              new RepairCaseDetail.PaymentParty(v.payeeKind().name(), v.payeeLabel()),
              v.amount(),
              v.paidOn(),
              v.evidenceKind(),
              v.recordedBy(),
              v.versionNo(),
              v.response(),
              v.confirmedAmount(),
              // 확인 강도는 보이는 사진·응답으로 정한다(공유 중단 뒤 맞아요가 보이지 않으면 양측 확인으로 보이지 않음)
              ConfirmStrength.of(!evidence.isEmpty(), v.response() == PaymentResponse.ACK),
              v.responseReason(),
              v.respondedAt(),
              v.createdAt(),
              v.stamped(),
              v.nextRerequestAt(),
              supplements.getOrDefault(v.id(), List.of()),
              evidence,
              corrections,
              List.copyOf(buttons)));
    }
    return result;
  }

  private static ProposalView view(Map<UUID, ProposalView> byId, UUID id) {
    ProposalView view = byId.get(id);
    if (view == null) {
      throw new IllegalStateException("head가 가리키는 안이 없어요: " + id);
    }
    return view;
  }

  private static RepairCaseDetail.ProposalTerms terms(ProposalView view) {
    return new RepairCaseDetail.ProposalTerms(
        view.id(), view.lines(), view.noCost(), view.proposedBy(), view.createdAt());
  }
}
