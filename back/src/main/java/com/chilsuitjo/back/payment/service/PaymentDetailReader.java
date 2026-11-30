package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.AnswerPayload;
import com.chilsuitjo.back.action.rule.AnswerSupport;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.dto.ConfirmedPayment;
import com.chilsuitjo.back.payment.dto.PaymentView;
import com.chilsuitjo.back.payment.dto.PaymentsSeen;
import com.chilsuitjo.back.payment.entity.Payment;
import com.chilsuitjo.back.payment.entity.PaymentVersion;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import com.chilsuitjo.back.payment.repository.PaymentVersionRepository;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.payment.rule.PaymentState;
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
   * 응답할 때 {@code PaymentStateStore}가 막는 범위와 같음). {@code recount}면(공유를 그만둔 뒤, 상세의 {@code asOf}) 응답도
   * 보이는 금액 응답 행동({@code RESPOND_AMOUNT})의 마지막 답으로 다시 정한다: 내 지불에 상대가 그 시각 뒤 단 답은 보이지 않고 확인 전으로
   * 보인다(03 6-6 9번, 불변식 18). 맞아요는 바꿀 수 없어 마지막 답이 곧 그 시각의 답이고, 확인 금액은 그 답이 본 판({@code
   * seen_version_no})의 금액이다(그 뒤 고쳐 다시 확인한 판은 보이지 않음). 아니면 지금 응답과 같이 확인한 판 그대로다. 응답 사유·시각은 어느 쪽이든
   * 보이는 마지막 응답 행동의 것이다. 그래서 공유를 그만두지 않았어도 이 지불들의 응답 행동을 한 번 더 읽는다(쿼리 하나).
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
    // 응답 사유·시각은 보이는 마지막 응답 행동에서 읽는다(공유를 그만둔 뒤에는 응답 자체도 이 행동으로 다시 정함)
    Map<UUID, ActionEntry> lastAnswers = new HashMap<>();
    for (ActionEntry answer : visibleAnswers(roomRecordId, visible.rows(), sees)) {
      lastAnswers.put(answer.target().id(), answer);
    }
    List<PaymentView> views = new ArrayList<>();
    long confirmedTotal = 0;
    long pendingTotal = 0;
    List<ConfirmedPayment> confirmedPayments = new ArrayList<>();
    for (Payment row : visible.rows()) {
      PaymentVersion current = visible.version(row.getCurrentVersionId());
      ActionEntry answer = lastAnswers.get(row.getId());
      PaymentResponse response =
          !recount
              ? row.getResponse()
              : answer == null ? PaymentResponse.PENDING : responseOf(answer);
      Long confirmedAmount = null;
      if (response == PaymentResponse.ACK) {
        PaymentVersion confirmed =
            recount
                ? versionSeenBy(row, visible, answer)
                : visible.version(row.getConfirmedVersionId());
        confirmedAmount = confirmed.getAmount();
        confirmedPayments.add(
            new ConfirmedPayment(
                confirmed.getPayerKind(), confirmed.getPayeeKind(), confirmed.getAmount()));
        if (confirmed.getPayeeKind() != PayeeKind.COUNTERPART) {
          confirmedTotal = Math.addExact(confirmedTotal, confirmed.getAmount());
        }
      }
      if (response == PaymentResponse.PENDING && current.getPayeeKind() != PayeeKind.COUNTERPART) {
        pendingTotal = Math.addExact(pendingTotal, current.getAmount());
      }
      boolean respondable =
          AnswerSupport.canAnswer(
              PaymentState.forResponding(
                      current.getRecordedBySide(), row.getResponse(), current.getNo())
                  .answerable(),
              viewer);
      views.add(
          new PaymentView(
              row.getId(),
              current.getPayerKind(),
              current.getPayerLabel(),
              current.getPayeeKind(),
              current.getPayeeLabel(),
              current.getAmount(),
              current.getPaidOn(),
              current.getEvidenceKind(),
              current.getRecordedBySide(),
              current.getNo(),
              response,
              confirmedAmount,
              response == PaymentResponse.PENDING || answer == null ? null : answer.reason(),
              response == PaymentResponse.PENDING || answer == null ? null : answer.createdAt(),
              respondable,
              row.getCreatedAt()));
    }
    return new PaymentsSeen(views, confirmedTotal, pendingTotal, confirmedPayments);
  }

  /**
   * 보이는 지불 [맞아요]마다 그 바로 뒤의 기준 금액, 행동 번호 순(수리비 나누기를 다시 계산할 때 {@code ProposalService.headAsSeen}에
   * 넘김). 보이는 범위는 {@link #asSeen}과 같고, 금액은 그 [맞아요]가 본 판의 금액이다. 같은 지불을 다시 맞아요하면(고친 판) 앞 금액을 빼고 새 금액을
   * 더한다. 받는 사람이 상대 당사자인 지불은 0으로 센다(기준 금액에 들지 않음, {@code PaymentRepository.sumConfirmed}와 같은 규칙).
   *
   * @param roomRecordId 호실 기록 ID
   * @param repairCaseId 수리 건 ID
   * @param sees 기록·행동을 남긴 측과 시각을 받아 보는 사람에게 보이는지
   * @return [맞아요] 지점들. 보이는 [맞아요]가 없으면 빈 목록
   */
  public List<ConfirmedTotal> confirmedTotalsAsSeen(
      UUID roomRecordId, UUID repairCaseId, BiPredicate<PartySide, Instant> sees) {
    Visible visible = visible(roomRecordId, repairCaseId, sees);
    Map<UUID, Payment> rowsById =
        visible.rows().stream().collect(Collectors.toMap(Payment::getId, Function.identity()));
    Map<UUID, Long> counted = new HashMap<>();
    List<ConfirmedTotal> totals = new ArrayList<>();
    long total = 0;
    for (ActionEntry answer : visibleAnswers(roomRecordId, visible.rows(), sees)) {
      if (responseOf(answer) != PaymentResponse.ACK) {
        continue;
      }
      UUID paymentId = answer.target().id();
      PaymentVersion seen = versionSeenBy(rowsById.get(paymentId), visible, answer);
      long amount = seen.getPayeeKind() == PayeeKind.COUNTERPART ? 0 : seen.getAmount();
      total = Math.addExact(Math.subtractExact(total, counted.getOrDefault(paymentId, 0L)), amount);
      counted.put(paymentId, amount);
      totals.add(new ConfirmedTotal(answer.roomSeq(), total));
    }
    return List.copyOf(totals);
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

  /** 보이는 지불들의 보이는 금액 응답 행동, 행동 번호 순. */
  private List<ActionEntry> visibleAnswers(
      UUID roomRecordId, List<Payment> visible, BiPredicate<PartySide, Instant> sees) {
    if (visible.isEmpty()) {
      return List.of();
    }
    List<ActionTarget> targets =
        visible.stream().map(row -> ActionTarget.payment(row.getId())).toList();
    return actions.findByTargets(roomRecordId, targets).stream()
        .filter(entry -> entry.type() == ActionType.RESPOND_AMOUNT)
        .filter(entry -> sees.test(entry.actorSide(), entry.createdAt()))
        .sorted(Comparator.comparingLong(ActionEntry::roomSeq))
        .toList();
  }

  /** 응답 행동이 본 판. 읽어 둔 판(지금·같이 확인한 판)에 없으면 따로 읽는다. */
  private PaymentVersion versionSeenBy(Payment row, Visible visible, ActionEntry answer) {
    Integer no = answer.seenVersionNo();
    if (no == null) {
      throw new IllegalStateException("지불 응답에 본 판 번호가 없어요: " + row.getId());
    }
    for (UUID id : new UUID[] {row.getCurrentVersionId(), row.getConfirmedVersionId()}) {
      PaymentVersion loaded = id == null ? null : visible.versionsById().get(id);
      if (loaded != null && loaded.getNo() == no) {
        return loaded;
      }
    }
    return versions
        .findByPaymentIdAndNo(row.getId(), no)
        .orElseThrow(() -> new IllegalStateException("지불 응답이 본 판이 없어요: " + row.getId() + "/" + no));
  }

  private static PaymentResponse responseOf(ActionEntry answer) {
    return PaymentResponse.valueOf(answer.payloadAs(AnswerPayload.class).answer().name());
  }
}
