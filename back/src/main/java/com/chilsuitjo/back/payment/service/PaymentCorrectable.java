package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.DigestInput;
import com.chilsuitjo.back.action.dto.PhotoDigest;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.correction.dto.AppliedVersion;
import com.chilsuitjo.back.correction.dto.CorrectableSnapshot;
import com.chilsuitjo.back.correction.rule.CorrectionTargetKind;
import com.chilsuitjo.back.correction.service.Correctable;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.payment.entity.Payment;
import com.chilsuitjo.back.payment.entity.PaymentVersion;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import com.chilsuitjo.back.payment.repository.PaymentStateStore;
import com.chilsuitjo.back.payment.repository.PaymentVersionRepository;
import com.chilsuitjo.back.payment.rule.PaymentAmountConfirmed;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.photo.service.PhotoService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** 지불의 금액과 날짜를 고친다(03 G, 06 MONEY-2). */
@Component
@RequiredArgsConstructor
public class PaymentCorrectable implements Correctable {

  private static final String AMOUNT = "amount";
  private static final String PAID_ON = "paidOn";

  private final PaymentRepository payments;
  private final PaymentVersionRepository versions;
  private final PaymentStateStore store;
  private final ActionRequestContext requestContext;
  private final ApplicationEventPublisher events;
  private final PhotoService photos;

  @Override
  public CorrectionTargetKind kind() {
    return CorrectionTargetKind.PAYMENT;
  }

  @Override
  public CorrectableSnapshot load(UUID targetId) {
    Payment payment = payment(targetId);
    PaymentVersion current = version(payment.getCurrentVersionId());
    UUID confirmedId = payment.getConfirmedVersionId();
    PaymentVersion confirmed = confirmedId == null ? null : version(confirmedId);
    return new CorrectableSnapshot(
        payment.getRoomRecordId(),
        current.getRecordedBySide(),
        current.getId(),
        confirmedId,
        current.getNo(),
        confirmed == null ? null : confirmed.getNo(),
        fieldsOf(confirmed == null ? current : confirmed),
        false);
  }

  @Override
  public Map<String, Object> normalize(UUID targetId, Map<String, Object> changes, UUID memberId) {
    Map<String, Object> normalized = new HashMap<>();
    for (Map.Entry<String, Object> change : changes.entrySet()) {
      Object value = change.getValue();
      switch (change.getKey()) {
        case AMOUNT -> normalized.put(AMOUNT, amount(value));
        case PAID_ON -> normalized.put(PAID_ON, paidOn(value));
        default -> throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
    }
    return normalized;
  }

  @Override
  public AppliedVersion applyNow(UUID targetId, Map<String, Object> changes, PartySide bySide) {
    Payment payment = payment(targetId);
    PaymentVersion current = version(payment.getCurrentVersionId());
    Map<String, Object> next = new HashMap<>(fieldsOf(current));
    next.putAll(changes);
    PaymentVersion added = save(current, next);
    payment.moveCurrent(added.getId());
    return applied(added);
  }

  @Override
  public AppliedVersion mergeConfirmed(
      UUID targetId, UUID baseVersionId, String field, Object newValue) {
    Payment payment = payment(targetId);
    PaymentVersion current = version(payment.getCurrentVersionId());
    PaymentVersion confirmed = version(payment.getConfirmedVersionId());
    Map<String, Object> next = new HashMap<>(fieldsOf(confirmed));
    if (!confirmed.getId().equals(baseVersionId)
        && !Objects.equals(fieldsOf(version(baseVersionId)).get(field), next.get(field))) {
      throw new BusinessException(ErrorCode.VERSION_CONFLICT);
    }
    next.put(field, newValue);
    PaymentVersion added = save(current, next);
    payment.moveCurrentAndConfirmed(added.getId());
    if (payment.getResponse() == PaymentResponse.ACK) {
      // 같은 트랜잭션에서 제안 리스너가 새 확인 합계를 읽는다.
      payments.flush();
      events.publishEvent(
          new PaymentAmountConfirmed(
              payment.getRoomRecordId(), payment.getRepairCaseId(), payment.getId()));
    } else {
      store.restartAmountConfirm(payment, current.getRecordedBySide());
    }
    return applied(added);
  }

  @Override
  public DigestInput digestOf(UUID versionId) {
    return PaymentStateStore.digest(version(versionId));
  }

  @Override
  public Instant lastRerequestAt(UUID targetId) {
    return store.lastRerequestAt(targetId);
  }

  @Override
  public List<PhotoDigest> attachEvidence(
      ActionCommand command, UUID targetId, UUID correctionRequestId, List<String> uploadTickets) {
    return store.attachCorrectionEvidence(
        command, payment(targetId), correctionRequestId, uploadTickets);
  }

  /** 근거 사진 파일을 트랜잭션 전에 준비한다(#275, {@link PhotoService#prepare}). */
  @Override
  public void prepareEvidence(UUID roomRecordId, UUID memberId, List<String> uploadTickets) {
    photos.prepare(roomRecordId, memberId, uploadTickets);
  }

  private PaymentVersion save(PaymentVersion current, Map<String, Object> fields) {
    return versions.save(
        new PaymentVersion(
            Uuids.v7(),
            current.getRoomRecordId(),
            current.getPaymentId(),
            current.getNo() + 1,
            current.getPayerKind(),
            current.getPayerLabel(),
            current.getPayeeKind(),
            current.getPayeeLabel(),
            ((Number) fields.get(AMOUNT)).longValue(),
            LocalDate.parse((String) fields.get(PAID_ON)),
            current.getRecordedBySide(),
            current.getEvidenceKind(),
            current.getId(),
            requestContext.at()));
  }

  private static Map<String, Object> fieldsOf(PaymentVersion version) {
    return Map.of(AMOUNT, version.getAmount(), PAID_ON, version.getPaidOn().toString());
  }

  private static long amount(Object value) {
    if (!(value instanceof Number number)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    try {
      long amount = new BigDecimal(number.toString()).longValueExact();
      if (amount < 0) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
      return amount;
    } catch (ArithmeticException | NumberFormatException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
  }

  private static String paidOn(Object value) {
    if (!(value instanceof String text)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    try {
      return LocalDate.parse(text).toString();
    } catch (DateTimeParseException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
  }

  private static AppliedVersion applied(PaymentVersion version) {
    return new AppliedVersion(version.getId(), version.getNo(), PaymentStateStore.digest(version));
  }

  private Payment payment(UUID id) {
    return payments.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
  }

  private PaymentVersion version(UUID id) {
    return versions.findById(id).orElseThrow(() -> new IllegalStateException("지불 판이 없어요: " + id));
  }
}
