package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.MoneyAwaitingConfirm;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.settlement.repository.SettlementTransferRepository;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link MoneyAwaitingConfirm}의 settlement 구현(#471 D 7305564066). 상대가 연결하거나 다시 공유할 때 열 정산 송금의 수령 확인
 * 요청({@code RECEIPT_CONFIRM})을 맡는다.
 *
 * <p>주는 송금: 받는 측의 상대가 기록했고, 응답이 아직 없고({@code PENDING}), 수령 확인 요청이 한 번도 없었던 것. 연결 전·공유 중단 중에 남긴 송금은
 * 요청 없이 기록만 남아 이 조건에 든다({@code TransferStateStore.canAsk}). 요청이 있었던 송금(공유 중단으로 닫힌 것 포함)은 주지 않는다: 송금
 * 내용이 그대로라 닫힌 요청을 되살리지 않고 기록한 쪽의 다시 요청으로 남긴다(06 CONS-3j). {@code PaymentAwaitingConfirm}과 같은 기준이다.
 *
 * <p>공유 중단 동안 송금을 고친 내용은 이 포트가 아니라 {@code CorrectionsAwaitingConfirm}이 연다. 송금에는 공개 시각({@code
 * first_shown_at}) 칸이 없어 {@link #markShown}은 기본(아무것도 안 함) 그대로다.
 */
@Service
@RequiredArgsConstructor
public class TransferAwaitingConfirm implements MoneyAwaitingConfirm {

  private final SettlementTransferRepository transfers;
  private final WaitQuery waits;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<MoneyAwaiting> of(UUID roomRecordId, PartySide recipientSide) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    PartySide requester = counterpartOf(Objects.requireNonNull(recipientSide, "recipientSide"));
    return transfers.findPendingIdsRecordedBy(roomRecordId, requester).stream()
        .map(id -> RequestTarget.of(TargetKind.SETTLEMENT_TRANSFER, id))
        .filter(target -> waits.latest(RequestKind.RECEIPT_CONFIRM, target).isEmpty())
        .map(target -> new MoneyAwaiting(RequestKind.RECEIPT_CONFIRM, target, requester))
        .toList();
  }

  private static PartySide counterpartOf(PartySide side) {
    return side == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
  }
}
