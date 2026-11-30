package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.AnswerPayload;
import com.chilsuitjo.back.action.rule.AnswerSupport;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.PartySide;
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
   * 이 수리 건에서 보는 사람에게 보이는 지불과 그 확인된 합.
   *
   * <p>지불은 기록한 측·기록한 시각이 {@code sees}를 지날 때만 보인다(공유를 그만둔 뒤 상대가 남긴 지불, 상대 탈퇴 때 탈퇴자가 중단 동안 남긴 지불은 빠짐.
   * 응답할 때 {@code PaymentStateStore}가 막는 범위와 같음). {@code recount}면(공유를 그만둔 뒤, 상세의 {@code asOf}) 응답도
   * 보이는 금액 응답 행동({@code RESPOND_AMOUNT})의 마지막 답으로 다시 정한다: 내 지불에 상대가 그 시각 뒤 단 답은 보이지 않고 확인 전으로
   * 보인다(03 6-6 9번, 불변식 18). 맞아요는 바꿀 수 없어 마지막 답이 곧 그 시각의 답이다. 아니면 지금 응답 그대로다.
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
    List<Payment> rows =
        payments.findByRoomRecordIdAndRepairCaseIdOrderByCreatedAtAscIdAsc(
            roomRecordId, repairCaseId);
    if (rows.isEmpty()) {
      return new PaymentsSeen(List.of(), 0);
    }
    Set<UUID> versionIds = new HashSet<>();
    for (Payment row : rows) {
      versionIds.add(row.getCurrentVersionId());
      if (row.getConfirmedVersionId() != null) {
        versionIds.add(row.getConfirmedVersionId());
      }
    }
    Map<UUID, PaymentVersion> byId =
        versions.findAllById(versionIds).stream()
            .collect(Collectors.toMap(PaymentVersion::getId, Function.identity()));
    List<Payment> visible = new ArrayList<>();
    for (Payment row : rows) {
      PaymentVersion current = versionOf(byId, row.getCurrentVersionId());
      if (sees.test(current.getRecordedBySide(), row.getCreatedAt())) {
        visible.add(row);
      }
    }
    Map<UUID, PaymentResponse> seenResponses =
        recount ? responsesAsSeen(roomRecordId, visible, sees) : Map.of();
    List<PaymentView> views = new ArrayList<>();
    long confirmedTotal = 0;
    for (Payment row : visible) {
      PaymentVersion current = versionOf(byId, row.getCurrentVersionId());
      PaymentResponse response =
          recount
              ? seenResponses.getOrDefault(row.getId(), PaymentResponse.PENDING)
              : row.getResponse();
      Long confirmedAmount = null;
      if (response == PaymentResponse.ACK) {
        PaymentVersion confirmed = versionOf(byId, row.getConfirmedVersionId());
        confirmedAmount = confirmed.getAmount();
        if (confirmed.getPayeeKind() != PayeeKind.COUNTERPART) {
          confirmedTotal += confirmed.getAmount();
        }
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
              respondable,
              row.getCreatedAt()));
    }
    return new PaymentsSeen(views, confirmedTotal);
  }

  /** 지불마다 보이는 금액 응답 행동의 마지막 답({@code room_seq} 순). 보이는 답이 없으면 넣지 않는다. */
  private Map<UUID, PaymentResponse> responsesAsSeen(
      UUID roomRecordId, List<Payment> visible, BiPredicate<PartySide, Instant> sees) {
    if (visible.isEmpty()) {
      return Map.of();
    }
    List<ActionTarget> targets =
        visible.stream().map(row -> ActionTarget.payment(row.getId())).toList();
    Map<UUID, PaymentResponse> result = new HashMap<>();
    for (ActionEntry entry : actions.findByTargets(roomRecordId, targets)) {
      if (entry.type() == ActionType.RESPOND_AMOUNT
          && sees.test(entry.actorSide(), entry.createdAt())) {
        result.put(
            entry.target().id(),
            PaymentResponse.valueOf(entry.payloadAs(AnswerPayload.class).answer().name()));
      }
    }
    return result;
  }

  private static PaymentVersion versionOf(Map<UUID, PaymentVersion> byId, UUID versionId) {
    PaymentVersion version = byId.get(versionId);
    if (version == null) {
      throw new IllegalStateException("지불 판이 없어요: " + versionId);
    }
    return version;
  }
}
