package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.AnswerPayload;
import com.chilsuitjo.back.action.rule.AnswerSupport;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.correction.dto.AppliedVersion;
import com.chilsuitjo.back.correction.service.CorrectionReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.payment.dto.ConfirmedPayment;
import com.chilsuitjo.back.payment.dto.PaymentView;
import com.chilsuitjo.back.payment.dto.PaymentsSeen;
import com.chilsuitjo.back.payment.entity.Payment;
import com.chilsuitjo.back.payment.entity.PaymentVersion;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import com.chilsuitjo.back.payment.repository.PaymentStateStore;
import com.chilsuitjo.back.payment.repository.PaymentVersionRepository;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.payment.rule.PaymentState;
import com.chilsuitjo.back.payment.rule.PaymentTransitions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 수리 건 상세의 지불 목록 읽기(06 4-6 {@code money.payments}, #545). 잠그지 않고 읽고, 부르는 쪽의 읽기 트랜잭션 안에서 돈다.
 *
 * <p>보이는 범위는 부르는 쪽(repair)이 수리 건 상세와 같은 기준({@code RepairSight.sees})을 넘겨 정한다. 그래서 상세의 다른 영역·{@code
 * money.status}와 같은 시점이 된다. {@link PaymentReader}와 나눈 이유: 그쪽은 사진 한도가 부르는 저장소 전용 창구라 행동 기록 읽기를 섞지
 * 않는다.
 */
@Service
@RequiredArgsConstructor
public class PaymentDetailReader {

  private final PaymentRepository payments;
  private final PaymentVersionRepository versions;
  private final ActionReader actions;
  private final CorrectionReader corrections;
  private final PaymentStateStore store;
  private final PaymentTransitions rules;
  private final Clock clock;

  /** 지불 하나의 보충과 고친 내용 재요청에 적용할 마지막 요청 시각. */
  public Instant lastRerequestAt(UUID paymentId) {
    return store.lastRerequestAt(paymentId);
  }

  /** 지불 보충 버튼에 실제 요청과 같은 조건을 적용한다. */
  public boolean canSupplement(UUID roomRecordId, PaymentView payment, PartySide side) {
    if (side != payment.recordedBy()
        || (payment.currentResponse() != PaymentResponse.NEED_MORE
            && payment.currentResponse() != PaymentResponse.DISPUTE)
        || !store.canAskAmount(roomRecordId, side)) {
      return false;
    }
    PaymentState state =
        PaymentState.forSupplementing(
            payment.recordedBy(),
            payment.currentResponse(),
            payment.versionNo(),
            store.lastRerequestAt(payment.id()),
            true);
    return rules.canSupplement(state, side, clock.instant());
  }

  /**
   * 공유를 그만둔 뒤 다시 계산할 때, 보이는 지불 [맞아요] 하나 바로 뒤의 기준 금액(03 1-2 "금액").
   *
   * @param roomSeq 그 [맞아요] 행동의 호실 행동 번호
   * @param total 그 뒤의 기준 금액(상대 당사자에게 준 돈 제외)
   */
  public record ConfirmedTotal(long roomSeq, long total) {}

  /**
   * 이 수리 건에서 보는 사람에게 보이는 지불과 그 확인된 합·확인 중인 합.
   *
   * <p>지불은 기록한 측·기록한 시각이 {@code sees}를 지날 때만 보인다(공유를 그만둔 뒤 상대가 남긴 지불, 상대 탈퇴 때 탈퇴자가 중단 동안 남긴 지불은 빠짐.
   * 응답할 때 {@code PaymentStateStore}가 막는 범위와 같음). 공유 중단 시점으로 다시 계산할 때는 응답뿐 아니라 보이는 보충과 고치기 행동도 순서대로
   * 적용한다. 도장과 다음 요청 시각도 그때는 보이는 응답·보충·고친 내용 다시 요청으로 정한다(공유를 그만둔 뒤 상대의 행동 시각이 드러나지 않게).
   *
   * <p>{@link PaymentView#respondable()}은 실제 응답과 같은 판단({@code AnswerSupport.canAnswer})을 지금 상태로
   * 본다(상세의 {@code availableActions} 원칙).
   *
   * @param roomRecordId 호실 기록 ID
   * @param repairCaseId 수리 건 ID
   * @param viewer 보는 측
   * @param sees 기록·행동을 남긴 측과 시각을 받아 보는 사람에게 보이는지
   * @param recount 응답까지 보이는 행동으로 다시 정할지
   * @return 보이는 지불과 확인된 합. 다른 호실의 수리 건이면 빈 목록과 0
   */
  public PaymentsSeen asSeen(
      UUID roomRecordId,
      UUID repairCaseId,
      PartySide viewer,
      BiPredicate<PartySide, Instant> sees,
      boolean recount) {
    Visible visible = visible(roomRecordId, repairCaseId, sees);
    if (visible.rows().isEmpty()) {
      return new PaymentsSeen(List.of(), 0, 0, List.of());
    }
    Replay replay = replay(roomRecordId, visible, sees, recount);
    List<PaymentView> views = new ArrayList<>();
    long confirmedTotal = 0;
    long pendingTotal = 0;
    List<ConfirmedPayment> confirmedPayments = new ArrayList<>();
    for (Payment row : visible.rows()) {
      PaymentVersion current = visible.version(row.getCurrentVersionId());
      Shown shown = replay.payments().getOrDefault(row.getId(), Shown.INITIAL);
      PaymentVersion front = recount ? versionAt(row, visible, shown.versionNo()) : current;
      PaymentResponse response = recount ? shown.response() : row.getResponse();
      ActionEntry answer = shown.amountAnswer();
      Long confirmedAmount = null;
      if (response == PaymentResponse.ACK) {
        PaymentVersion confirmed = recount ? front : visible.version(row.getConfirmedVersionId());
        confirmedAmount = confirmed.getAmount();
        // 상대 당사자에게 준 지불도 넣는다(합계와 달리 정산 후보 계산이 따로 셈). 공유 중단 조회면 보이는 고치기까지 적용한 판이다
        confirmedPayments.add(
            new ConfirmedPayment(
                confirmed.getPayerKind(), confirmed.getPayeeKind(), confirmed.getAmount()));
        confirmedTotal = Math.addExact(confirmedTotal, countedAmount(confirmed));
      }
      if (response == PaymentResponse.PENDING) {
        pendingTotal = Math.addExact(pendingTotal, countedAmount(front));
      }
      boolean respondable =
          front.getNo() == current.getNo()
              && AnswerSupport.canAnswer(
                  PaymentState.forResponding(
                          current.getRecordedBySide(), row.getResponse(), current.getNo())
                      .answerable(),
                  viewer);
      views.add(
          new PaymentView(
              row.getId(),
              front.getPayerKind(),
              front.getPayerLabel(),
              front.getPayeeKind(),
              front.getPayeeLabel(),
              front.getAmount(),
              front.getPaidOn(),
              front.getEvidenceKind(),
              front.getRecordedBySide(),
              front.getNo(),
              response,
              confirmedAmount,
              response == PaymentResponse.PENDING || answer == null ? null : answer.reason(),
              response == PaymentResponse.PENDING || answer == null ? null : answer.createdAt(),
              respondable,
              row.getResponse(),
              row.getCreatedAt(),
              recount ? shown.stamped() : row.getConfirmedVersionId() != null,
              rules.nextRerequestAt(
                  recount ? shown.lastRerequestAt() : store.lastRerequestAt(row.getId()))));
    }
    return new PaymentsSeen(views, confirmedTotal, pendingTotal, confirmedPayments);
  }

  /**
   * 보이는 금액 맞아요와 이미 금액을 확인한 지불의 고친 내용 맞아요 직후의 기준 금액을 행동 번호 순으로 돌려준다. 보이는 범위는 {@link #asSeen}과 같고, 판이
   * 바뀌면 앞 금액을 빼고 새 금액을 더한다. 받는 사람이 상대 당사자인 지불은 0으로 센다 ({@code PaymentRepository.sumConfirmed}와 같은
   * 규칙).
   *
   * @param roomRecordId 호실 기록 ID
   * @param repairCaseId 수리 건 ID
   * @param sees 기록·행동을 남긴 측과 시각을 받아 보는 사람에게 보이는지
   * @return 확인 합계가 정해지는 지점들. 없으면 빈 목록
   */
  public List<ConfirmedTotal> confirmedTotalsAsSeen(
      UUID roomRecordId, UUID repairCaseId, BiPredicate<PartySide, Instant> sees) {
    return replay(roomRecordId, visible(roomRecordId, repairCaseId, sees), sees, true).totals();
  }

  /** 보이는 지불 행(기록 순서)과 그 지금 판·같이 확인한 판. */
  private record Visible(List<Payment> rows, Map<UUID, PaymentVersion> versionsById) {
    PaymentVersion version(UUID versionId) {
      PaymentVersion version = versionsById.get(versionId);
      if (version == null) {
        throw new IllegalStateException("지불 판이 없어요: " + versionId);
      }
      return version;
    }
  }

  /**
   * 보이는 행동을 적용한 지불 하나.
   *
   * @param stamped 보이는 금액 응답이 있었는지({@code Payment.confirmedVersionId}가 생기는 때와 같음)
   * @param lastRerequestAt 보이는 보충·고친 내용 다시 요청 중 마지막 시각({@code PaymentStateStore.lastRerequestAt}과
   *     같은 범위)
   */
  private record Shown(
      int versionNo,
      PaymentResponse response,
      ActionEntry amountAnswer,
      boolean stamped,
      Instant lastRerequestAt) {
    private static final Shown INITIAL = new Shown(1, PaymentResponse.PENDING, null, false, null);

    private Shown apply(ActionEntry action) {
      return switch (action.type()) {
        case RESPOND_AMOUNT ->
            new Shown(action.seenVersionNo(), responseOf(action), action, true, lastRerequestAt);
        case SUPPLEMENT_PAYMENT ->
            new Shown(versionNo, PaymentResponse.PENDING, null, stamped, action.createdAt());
        case RESUBMIT_CORRECTION ->
            new Shown(versionNo, response, amountAnswer, stamped, action.createdAt());
        case CORRECT ->
            new Shown(appliedVersionNo(action), response, amountAnswer, stamped, lastRerequestAt);
        case RESPOND_CORRECTION ->
            response == PaymentResponse.ACK
                ? new Shown(
                    appliedVersionNo(action), response, amountAnswer, stamped, lastRerequestAt)
                : new Shown(
                    appliedVersionNo(action),
                    PaymentResponse.PENDING,
                    null,
                    stamped,
                    lastRerequestAt);
        default -> throw new IllegalArgumentException("지불을 바꾸는 행동이 아니에요: " + action.type());
      };
    }
  }

  private record Replay(Map<UUID, Shown> payments, List<ConfirmedTotal> totals) {}

  private Replay replay(
      UUID roomRecordId, Visible visible, BiPredicate<PartySide, Instant> sees, boolean recount) {
    Map<UUID, Payment> rows =
        visible.rows().stream().collect(Collectors.toMap(Payment::getId, Function.identity()));
    Map<UUID, Shown> shown = new HashMap<>();
    Map<UUID, Long> counted = new HashMap<>();
    List<ConfirmedTotal> totals = new ArrayList<>();
    long total = 0;
    for (PaymentAction item : visibleActions(roomRecordId, visible.rows(), sees, recount)) {
      ActionEntry action = item.action();
      UUID paymentId = item.paymentId();
      Shown next = shown.getOrDefault(paymentId, Shown.INITIAL).apply(action);
      shown.put(paymentId, next);
      if (!recount
          || next.response() != PaymentResponse.ACK
          || (action.type() != ActionType.RESPOND_AMOUNT
              && action.type() != ActionType.RESPOND_CORRECTION)) {
        continue;
      }
      long amount = countedAmount(versionAt(rows.get(paymentId), visible, next.versionNo()));
      total = Math.addExact(Math.subtractExact(total, counted.getOrDefault(paymentId, 0L)), amount);
      counted.put(paymentId, amount);
      totals.add(new ConfirmedTotal(action.roomSeq(), total));
    }
    return new Replay(shown, List.copyOf(totals));
  }

  private static long countedAmount(PaymentVersion version) {
    return version.getPayeeKind() == PayeeKind.COUNTERPART ? 0 : version.getAmount();
  }

  private Visible visible(
      UUID roomRecordId, UUID repairCaseId, BiPredicate<PartySide, Instant> sees) {
    List<Payment> rows =
        payments.findByRoomRecordIdAndRepairCaseIdOrderByCreatedAtAscIdAsc(
            roomRecordId, repairCaseId);
    if (rows.isEmpty()) {
      return new Visible(List.of(), Map.of());
    }
    Set<UUID> versionIds = new HashSet<>();
    for (Payment row : rows) {
      versionIds.add(row.getCurrentVersionId());
      if (row.getConfirmedVersionId() != null) {
        versionIds.add(row.getConfirmedVersionId());
      }
    }
    Visible all =
        new Visible(
            rows,
            versions.findAllById(versionIds).stream()
                .collect(Collectors.toMap(PaymentVersion::getId, Function.identity())));
    List<Payment> visible = new ArrayList<>();
    for (Payment row : rows) {
      PaymentVersion current = all.version(row.getCurrentVersionId());
      if (sees.test(current.getRecordedBySide(), row.getCreatedAt())) {
        visible.add(row);
      }
    }
    return new Visible(visible, all.versionsById());
  }

  private record PaymentAction(UUID paymentId, ActionEntry action) {}

  /** 지불과 그 고친 내용의 보이는 행동. 서로 다른 대상을 합쳐 호실 행동 번호 순으로 적용한다. */
  private List<PaymentAction> visibleActions(
      UUID roomRecordId,
      List<Payment> visible,
      BiPredicate<PartySide, Instant> sees,
      boolean recount) {
    if (visible.isEmpty()) {
      return List.of();
    }
    List<UUID> paymentIds = visible.stream().map(Payment::getId).toList();
    Map<UUID, UUID> paymentByCorrection =
        recount ? corrections.paymentIdsByCorrection(paymentIds) : Map.of();
    List<ActionTarget> targets = new ArrayList<>();
    paymentIds.forEach(id -> targets.add(ActionTarget.payment(id)));
    paymentByCorrection.keySet().forEach(id -> targets.add(ActionTarget.correctionRequest(id)));
    return actions.findByTargets(roomRecordId, targets).stream()
        .filter(entry ->
            entry.type() == ActionType.RESPOND_AMOUNT
                || (recount && entry.type() == ActionType.SUPPLEMENT_PAYMENT)
                || (recount && entry.type() == ActionType.RESUBMIT_CORRECTION)
                || (recount && appliedVersionNo(entry) != null))
        .filter(entry -> sees.test(entry.actorSide(), entry.createdAt()))
        .sorted(Comparator.comparingLong(ActionEntry::roomSeq))
        .map(entry ->
            new PaymentAction(
                entry.target().kind() == TargetKind.PAYMENT
                    ? entry.target().id()
                    : paymentByCorrection.get(entry.target().id()),
                entry))
        .toList();
  }

  private static Integer appliedVersionNo(ActionEntry entry) {
    Object versionNo = entry.payload().get(AppliedVersion.APPLIED_VERSION_NO);
    return versionNo instanceof Number number ? number.intValue() : null;
  }

  /** 읽어 둔 판(지금·도장 판)에 없으면 그 번호의 판을 읽는다. */
  private PaymentVersion versionAt(Payment row, Visible visible, int no) {
    PaymentVersion current = visible.version(row.getCurrentVersionId());
    if (current.getNo() == no) {
      return current;
    }
    if (row.getConfirmedVersionId() != null) {
      PaymentVersion confirmed = visible.version(row.getConfirmedVersionId());
      if (confirmed.getNo() == no) {
        return confirmed;
      }
    }
    return versions
        .findByPaymentIdAndNo(row.getId(), no)
        .orElseThrow(() -> new IllegalStateException("지불 판이 없어요: " + row.getId() + "/" + no));
  }

  private static PaymentResponse responseOf(ActionEntry answer) {
    return PaymentResponse.valueOf(answer.payloadAs(AnswerPayload.class).answer().name());
  }
}
