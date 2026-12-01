package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestUnconfirmed;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.repair.repository.RepairStateStore;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 하자 확인 요청이 미확인이 되면 그 수리 건의 하자 인정을 상대 미확인으로 바꾼다(#689, 03 D 하자 인정 "상대 미확인", 1-1 "미확인").
 * notification이 repair를 부르지 않도록(09 3장) D 미확인 작업자가 내는 이벤트를 듣는다.
 *
 * <p>같은 트랜잭션의 동기 {@code @EventListener}다: 작업자의 {@code MARK_UNCONFIRMED} 단계 {@code save} 안에서 돈다. 여기서
 * 실패하면 요청의 미확인·행동·알림까지 모두 되돌아간다. 종료 확인({@code CLOSE_CONFIRM})은 미확인이어도 수리 진행을 바꾸지 않는다(혼자 종료를 열지 않음,
 * #370). 다른 종류의 요청은 보지 않는다.
 */
@Component
@RequiredArgsConstructor
public class RepairUnconfirmedListener {

  private final RepairStateStore store;

  @EventListener
  public void on(RequestUnconfirmed event) {
    if (event.kind() != RequestKind.DEFECT_CONFIRM) {
      return;
    }
    RequestTarget target = event.target();
    if (target == null || target.kind() != TargetKind.REPAIR_CASE) {
      // 하자 확인 요청은 늘 수리 건을 가리킨다(RepairStateStore.defectRequest). 아니면 기록이 어긋났다
      throw new IllegalStateException("하자 확인 요청의 대상이 수리 건이 아니에요: " + event.responseRequestId());
    }
    store.markDefectUnconfirmed(event.roomRecordId(), target.id());
  }
}
