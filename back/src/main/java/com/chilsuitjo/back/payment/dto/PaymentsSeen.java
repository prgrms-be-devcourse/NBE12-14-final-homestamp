package com.chilsuitjo.back.payment.dto;

import java.util.List;

/**
 * 한 수리 건에서 보는 사람에게 보이는 지불과 그 확인된 합(읽기 전용, {@code PaymentDetailReader.asSeen}).
 *
 * @param payments 보이는 지불(기록 순서)
 * @param confirmedTotal 보이는 지불 중 보이는 응답이 맞아요인 것의 같이 확인한 금액 합. 받는 사람이 상대 당사자인 지불은 뺀다(수리비 나누기 기준 금액과
 *     같은 규칙, 05 2-5, {@code PaymentRepository.sumConfirmed}). 없으면 0
 */
public record PaymentsSeen(List<PaymentView> payments, long confirmedTotal) {

  public PaymentsSeen {
    payments = List.copyOf(payments);
  }
}
