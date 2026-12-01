package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.payment.rule.PaymentAmountConfirmed;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.service.ProposalService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 지불이 같이 확인되면 그 수리 건의 수리비 부담 안건을 새 확인된 합에 맞춘다(03 E "(자동) 지불 합계 변경", 06 MONEY-3b·3e, decisions
 * 2026-11-16). 금액 비교·합의 풀기·기다리던 안 닫기·알림은 모두 {@link ProposalService#rebase}가 한다. 여기서는 부르기만 한다.
 *
 * <p>{@code PaymentAmountConfirmed}는 지불 응답 행동의 {@code save} 안에서 나오는 동기 이벤트라, 이 리스너는 pipeline이 호실을
 * 잠근 그 트랜잭션 안에서 돈다({@code rebase}의 {@code MANDATORY}를 만족). 그래서 {@code @TransactionalEventListener}나
 * 비동기 리스너로 바꾸지 않는다({@code PaymentAmountConfirmed} 설명).
 *
 * <p>payment 이벤트를 하나 더 듣게 되면 이 클래스에 더하고 이름을 {@code RepairPaymentListener}로 바꾼다.
 */
@Component
@RequiredArgsConstructor
public class PaymentAmountConfirmedListener {

  private final ProposalService proposals;

  /**
   * 확인된 합이 바뀌었을 수 있는 수리비 부담 안건을 다시 맞춘다. 합이 그대로면 {@code rebase}가 아무것도 바꾸지 않는다(이벤트는 금액이 같아도 나옴).
   *
   * @param event 같이 확인된 지불의 호실·수리 건·지불
   */
  /**
   * 이 리스너의 순서. 같은 이벤트를 듣는 정산 항목 다시 맞추기(settlement {@code RepairSourceListener}, SET-2c)는 이보다 뒤에 돌아
   * 풀린 합의를 본다.
   */
  public static final int ORDER = 0;

  @Order(ORDER)
  @EventListener
  public void rebaseRepairBurden(PaymentAmountConfirmed event) {
    proposals.rebase(
        event.roomRecordId(), new AgendaRef(AgendaKind.REPAIR_BURDEN, event.repairCaseId()));
  }
}
