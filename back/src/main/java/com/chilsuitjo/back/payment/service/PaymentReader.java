package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.AnswerPayload;
import com.chilsuitjo.back.action.rule.AnswerSupport;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.dto.PaymentDetail;
import com.chilsuitjo.back.payment.entity.Payment;
import com.chilsuitjo.back.payment.entity.PaymentVersion;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import com.chilsuitjo.back.payment.repository.PaymentVersionRepository;
import com.chilsuitjo.back.payment.rule.ConfirmStrength;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.payment.rule.PaymentState;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.rule.PhotoTargetType;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.room.dto.RoomAccess;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지불 읽기(잠그지 않음). {@link PaymentService}와 나눈 이유: 수리 건 사진 한도({@code RepairPhotos})가 이 값을 읽는데, 그
 * {@code RepairPhotos}를 지불 기록이 {@link RepairPhotoScope}로 부른다. {@code PaymentService}에 두면 빈끼리 고리가
 * 생긴다.
 */
@Service
@RequiredArgsConstructor
public class PaymentReader {

  private final PaymentRepository payments;
  private final PaymentVersionRepository versions;
  private final ActionReader actions;
  private final PhotoService photos;

  /** 이 수리 건의 지불 ID 모두(기록 순서). 확인 전·이견도 넣는다. 다른 호실의 수리 건이면 비어 있다. */
  public List<UUID> idsByRepairCase(UUID roomRecordId, UUID repairCaseId) {
    return payments.findIds(roomRecordId, repairCaseId);
  }

  /**
   * 이 지불이 속한 수리 건(홈 "내가 답할 것"에서 금액 확인·지불 고친 내용 확인을 수리 상세로 보낼 때, #510). 이 호실의 지불이 아니면 비어 있다. 부르는 쪽이
   * 그 호실 당사자인지 먼저 본다.
   */
  public Optional<UUID> repairCaseOf(UUID roomRecordId, UUID paymentId) {
    return payments.findByIdAndRoomRecordId(paymentId, roomRecordId).map(Payment::getRepairCaseId);
  }

  /**
   * 같은 수리 건의 지불 상세. 호출자가 같은 호실과 회원의 권한을 확인하고, 수리 건 상세와 같은 보이는 범위를 넘긴다. 지불과 응답은 각각 남긴 측과 시각으로 거르고,
   * 응답 버튼은 요청과 같은 현재 상태로 판단한다.
   */
  @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
  public List<PaymentDetail> forRepairCase(
      UUID repairCaseId, RoomAccess viewer, RoomGate gate, BiPredicate<PartySide, Instant> sees) {
    UUID roomRecordId = viewer.roomRecordId();
    List<Payment> rows =
        payments.findByRoomRecordIdAndRepairCaseIdOrderByCreatedAtAscIdAsc(
            roomRecordId, repairCaseId);

    Map<UUID, PaymentVersion> versionsById = new HashMap<>();
    for (PaymentVersion version :
        versions.findAllById(rows.stream().map(Payment::getCurrentVersionId).toList())) {
      versionsById.put(version.getId(), version);
    }

    List<Payment> visible = new ArrayList<>();
    for (Payment payment : rows) {
      PaymentVersion version = currentVersion(payment, versionsById);
      if (sees.test(version.getRecordedBySide(), payment.getCreatedAt())) {
        visible.add(payment);
      }
    }
    if (visible.isEmpty()) {
      return List.of();
    }

    List<ActionTarget> targets =
        visible.stream().map(payment -> ActionTarget.payment(payment.getId())).toList();
    Map<UUID, ActionEntry> latestAnswers = new HashMap<>();
    for (ActionEntry entry : actions.findByTargets(roomRecordId, targets)) {
      if (entry.type() == ActionType.RESPOND_AMOUNT
          && sees.test(entry.actorSide(), entry.createdAt())) {
        latestAnswers.put(entry.target().id(), entry);
      }
    }

    Map<PhotoTarget, List<PhotoCard>> cards =
        photos.cards(
            viewer, visible.stream().map(payment -> photoTarget(payment.getId())).toList());

    List<PaymentDetail> result = new ArrayList<>();
    for (Payment payment : visible) {
      result.add(
          toDetail(
              payment,
              currentVersion(payment, versionsById),
              latestAnswers.get(payment.getId()),
              cards.get(photoTarget(payment.getId())),
              gate));
    }
    return List.copyOf(result);
  }

  private static PaymentVersion currentVersion(
      Payment payment, Map<UUID, PaymentVersion> versionsById) {
    PaymentVersion version = versionsById.get(payment.getCurrentVersionId());
    if (version == null) {
      throw new IllegalStateException("지불의 지금 판이 없어요: " + payment.getId());
    }
    return version;
  }

  private static PhotoTarget photoTarget(UUID paymentId) {
    return new PhotoTarget.Ref(PhotoTargetType.PAYMENT, paymentId);
  }

  private static PaymentDetail toDetail(
      Payment payment,
      PaymentVersion version,
      ActionEntry answer,
      List<PhotoCard> cards,
      RoomGate gate) {
    PaymentResponse response =
        answer == null
            ? PaymentResponse.PENDING
            : PaymentResponse.valueOf(answer.payloadAs(AnswerPayload.class).answer().name());

    ConfirmStrength strength =
        cards.isEmpty() ? ConfirmStrength.ONE_SIDE : ConfirmStrength.EVIDENCE;
    if (response == PaymentResponse.ACK) {
      strength = ConfirmStrength.BOTH;
    }

    PaymentState current =
        PaymentState.forResponding(
            version.getRecordedBySide(), payment.getResponse(), version.getNo());
    boolean canRespond =
        gate.rejection(ActionType.RESPOND_AMOUNT).isEmpty()
            && AnswerSupport.canAnswer(current.answerable(), gate.side());

    return new PaymentDetail(
        payment.getId(),
        version.getNo(),
        version.getRecordedBySide(),
        payment.getCreatedAt(),
        version.getPayerKind(),
        version.getPayerLabel(),
        version.getPayeeKind(),
        version.getPayeeLabel(),
        version.getAmount(),
        version.getPaidOn(),
        version.getEvidenceKind(),
        strength,
        response,
        answer == null ? null : answer.reason(),
        answer == null ? null : answer.createdAt(),
        cards,
        canRespond ? List.of("respond") : List.of());
  }
}
