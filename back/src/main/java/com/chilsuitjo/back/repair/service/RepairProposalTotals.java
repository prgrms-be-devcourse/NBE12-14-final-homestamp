package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.payment.service.PaymentReader;
import com.chilsuitjo.back.proposal.service.ProposalService;
import java.util.List;

/** payment의 확인 지점을 proposal 재생 입력으로 바꾸는 수리 도메인 경계 변환. */
final class RepairProposalTotals {

  private RepairProposalTotals() {}

  static List<ProposalService.ConfirmedTotal> fromPayments(
      List<PaymentReader.ConfirmedTotal> totals) {
    return totals.stream()
        .map(point -> new ProposalService.ConfirmedTotal(point.roomSeq(), point.total()))
        .toList();
  }
}
