package com.chilsuitjo.back.payment.dto;

import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import java.util.Objects;

/**
 * 보는 사람에게 맞아요로 보이는 지불 하나의 같이 확인한 판(읽기 전용, {@code PaymentDetailReader.asSeen}). 홈의 돈이 남은 건(06
 * MONEY-5b)이 부담과 순 지출을 비교할 재료다. 지금 판이 아니라 같이 확인한 판이라, 고쳐 다시 확인을 기다리는 동안에도 확인된 내용으로 센다.
 *
 * @param payer 낸 사람 종류
 * @param payee 받는 사람 종류
 * @param amount 금액(원)
 */
public record ConfirmedPayment(PayerKind payer, PayeeKind payee, long amount) {

  public ConfirmedPayment {
    Objects.requireNonNull(payer, "payer");
    Objects.requireNonNull(payee, "payee");
  }
}
