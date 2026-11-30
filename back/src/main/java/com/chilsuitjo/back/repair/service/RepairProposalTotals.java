package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.payment.service.PaymentDetailReader;
import com.chilsuitjo.back.proposal.service.ProposalService;
import java.util.List;

/**
 * payment가 읽은 보이는 지불 [맞아요] 지점을 돈 안건 장치의 다시 계산 입력으로 옮긴다. payment와 proposal은 서로 모르고 repair가 둘을
 * 잇는다({@code repair → payment}·{@code repair → proposal}, 09 3장).
 */
final class RepairProposalTotals {

  private RepairProposalTotals() {}

  static List<ProposalService.ConfirmedTotal> fromPayments(
      List<PaymentDetailReader.ConfirmedTotal> totals) {
    return totals.stream()
        .map(point -> new ProposalService.ConfirmedTotal(point.roomSeq(), point.total()))
        .toList();
  }
}
