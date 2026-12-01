package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.payment.dto.ConfirmedPayment;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.repair.dto.RepairMoneyFacts;
import com.chilsuitjo.back.repair.rule.MoneyStatus;
import com.chilsuitjo.back.repair.service.RepairListService;
import com.chilsuitjo.back.settlement.rule.MoneyLeft;
import com.chilsuitjo.back.settlement.rule.RepairCandidates;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 홈의 "수리비 정리가 남은 수리 건" C 창구(06 MONEY-5, 4-2 {@code moneyLeft}, #369·#594). 홈(D)이 호실마다 부른다.
 *
 * <p>후보 수리 건과 보이는 돈 사실은 repair가 목록·상세와 같은 범위로 주고({@code RepairListService.moneyFacts}), 판단은 정산 후보와
 * 같은 금액 계산을 쓰는 {@link MoneyLeft}가 한다. 판단을 정산에 둔 이유: 금액 계산({@link RepairCandidates})이 정산에 있고,
 * repair가 정산을 부르면 패키지 고리가 생긴다(settlement → payment → repair).
 */
@Service
@RequiredArgsConstructor
public class MoneyLeftQuery {

  private final RepairListService repairs;

  /**
   * 이 회원에게 보이는 이 호실의 돈이 남은 수리 건, 등록 순. 남은 건이 없으면 빈 목록이다. 호실 당사자가 아니면 {@code NOT_FOUND}다. 호실 단계(정산
   * 완료 등)는 보지 않는다(부르는 쪽이 고름).
   *
   * @param roomRecordId 호실 기록
   * @param memberId 보는 회원
   * @return 수리 건마다 이유 하나와, {@code AMOUNT_GAP}이면 오갈 금액
   */
  public List<MoneyLeft.Left> read(UUID roomRecordId, UUID memberId) {
    return repairs.moneyFacts(roomRecordId, memberId).stream()
        .map(MoneyLeftQuery::money)
        .map(MoneyLeft::of)
        .flatMap(Optional::stream)
        .toList();
  }

  /** repair가 준 돈 사실을 후보 계산의 입력으로. 정산 조회({@code SettlementQueryService})도 같은 변환을 쓴다. */
  static RepairCandidates.RepairMoney money(RepairMoneyFacts facts) {
    return new RepairCandidates.RepairMoney(
        facts.repairCaseId(),
        statusOf(facts.status()),
        facts.agreedLines(),
        facts.confirmedPayments().stream().map(MoneyLeftQuery::payment).toList(),
        facts.anyPayment());
  }

  private static RepairCandidates.ConfirmedPayment payment(ConfirmedPayment paid) {
    return new RepairCandidates.ConfirmedPayment(paid.payer(), paid.payee(), paid.amount());
  }

  /** {@code RepairAgendaHeadStore.toMoneyStatus}의 반대. */
  static AgendaStatus statusOf(MoneyStatus status) {
    return switch (status) {
      case UNDECIDED -> AgendaStatus.NONE;
      case PENDING -> AgendaStatus.PENDING;
      case AGREED -> AgendaStatus.AGREED;
      case NO_COST -> AgendaStatus.NO_COST;
      case DISPUTE -> AgendaStatus.DISPUTE;
    };
  }
}
