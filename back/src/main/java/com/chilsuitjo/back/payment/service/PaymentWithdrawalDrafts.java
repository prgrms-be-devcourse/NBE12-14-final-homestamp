package com.chilsuitjo.back.payment.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.payment.entity.Payment;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import com.chilsuitjo.back.room.service.WithdrawalDrafts;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 탈퇴하는 측이 첫 판을 기록했고 보인 적 없는 지불({@link WithdrawalDrafts}, #775). */
@Service
@RequiredArgsConstructor
public class PaymentWithdrawalDrafts implements WithdrawalDrafts {

  private final PaymentRepository payments;

  @Override
  public TargetKind kind() {
    return TargetKind.PAYMENT;
  }

  @Override
  public List<UUID> draftsOf(UUID roomRecordId, PartySide withdrawerSide) {
    return payments.findNotShownRecordedBy(roomRecordId, withdrawerSide).stream()
        .map(Payment::getId)
        .toList();
  }
}
