package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.MoneyAwaitingConfirm;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link MoneyAwaitingConfirm}의 payment 구현(#471). 상대가 연결하거나 다시 공유할 때 열 금액 확인 요청({@code
 * AMOUNT_CONFIRM})과 그 순간 보이게 된 지불의 공개 시각을 맡는다.
 *
 * <p>주는 지불: 지금 판을 받는 측의 상대가 기록했고, 응답이 아직 없고({@code PENDING}), 금액 확인 요청이 한 번도 없었던 것. 연결 전·공유 중단 중에
 * 남긴 지불은 요청 없이 기록만 남아 이 조건에 든다({@code PaymentStateStore.openAmountConfirm}). 요청이 있었던 지불(공유 중단으로 닫힌
 * 것 포함)은 주지 않는다: 닫힌 요청을 되살리지 않는다(06 CONS-3j). 다시 공유의 {@code stoppedAt}은 지불에는 쓰지 않는다(요청이 없었는지로 이미
 * 갈림).
 */
@Service
@RequiredArgsConstructor
public class PaymentAwaitingConfirm implements MoneyAwaitingConfirm {

  private final PaymentRepository payments;
  private final WaitQuery waits;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<MoneyAwaiting> of(UUID roomRecordId, PartySide recipientSide, Instant stoppedAt) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    PartySide requester = counterpartOf(Objects.requireNonNull(recipientSide, "recipientSide"));
    return payments.findPendingIdsRecordedBy(roomRecordId, requester).stream()
        .map(id -> RequestTarget.of(TargetKind.PAYMENT, id))
        .filter(target -> waits.latest(RequestKind.AMOUNT_CONFIRM, target).isEmpty())
        .map(target -> new MoneyAwaiting(RequestKind.AMOUNT_CONFIRM, target, requester))
        .toList();
  }

  /** 받는 측의 상대가 남겨 아직 비어 있는 지불을 그 시각으로 채운다(이미 보인 지불은 그대로). */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markShown(UUID roomRecordId, PartySide recipientSide, Instant at) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(at, "at");
    payments
        .findNotShownRecordedBy(roomRecordId, counterpartOf(Objects.requireNonNull(recipientSide)))
        .forEach(row -> row.markShown(at));
  }

  private static PartySide counterpartOf(PartySide side) {
    return side == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
  }
}
