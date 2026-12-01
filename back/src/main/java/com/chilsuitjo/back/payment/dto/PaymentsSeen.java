package com.chilsuitjo.back.payment.dto;

import java.util.List;

/**
 * 한 수리 건에서 보는 사람에게 보이는 지불과 그 합(읽기 전용, {@code PaymentDetailReader.asSeen}).
 *
 * @param payments 보이는 지불(기록 순서)
 * @param confirmedTotal 보이는 지불 중 보이는 응답이 맞아요인 것의 같이 확인한 금액 합. 받는 사람이 상대 당사자인 지불은 뺀다(수리비 나누기 기준 금액과
 *     같은 규칙, 05 2-5, {@code PaymentRepository.sumConfirmed}). 없으면 0
 * @param pendingTotal 보이는 지불 중 보이는 응답이 확인 전({@code PENDING})인 것의 지금 판 금액 합(03 1-2 "확인 중 +○원 · 확인되면
 *     나누기에 들어가요"). 받는 사람이 상대 당사자인 지불은 뺀다. 보류·이견은 넣지 않는다(지불마다 응답과 사유가 따로 보임). 없으면 0
 * @param confirmed 보이는 응답이 맞아요인 지불의 같이 확인한 판(기록 순서). 받는 사람이 상대 당사자인 지불도 넣는다(정산 후보 계산의 순 지출에서 따로 셈,
 *     {@code RepairCandidates})
 */
public record PaymentsSeen(
    List<PaymentView> payments,
    long confirmedTotal,
    long pendingTotal,
    List<ConfirmedPayment> confirmed) {

  public PaymentsSeen {
    payments = List.copyOf(payments);
    confirmed = List.copyOf(confirmed);
  }
}
