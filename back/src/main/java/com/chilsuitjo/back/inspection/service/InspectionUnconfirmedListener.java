package com.chilsuitjo.back.inspection.service;

import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.inspection.repository.InspectionItemStateStore;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestUnconfirmed;
import com.chilsuitjo.back.notification.rule.RequestKind;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 점검 확인 요청이 미확인이 되면 그 방향의 항목을 상대 미확인으로 표시하고, 모두 정리됐으면 자동으로 잠근다(#460, #392 Q1 "미확인으로 모두 정리되면 자동 잠금",
 * #370 A-9). notification이 inspection을 부르지 않도록(09 3장) D 미확인 작업자가 내는 이벤트를 듣는다.
 *
 * <p>같은 트랜잭션의 동기 {@code @EventListener}다: 작업자의 {@code MARK_UNCONFIRMED} 단계 {@code save} 안에서 돌고, 잠금은
 * 그 단계의 딸린 서버 행동 {@code LOCK}으로 남는다. 여기서 실패하면 요청의 미확인·행동·알림까지 모두 되돌아간다. 다른 종류의 요청은 보지 않는다.
 */
@Component
@RequiredArgsConstructor
public class InspectionUnconfirmedListener {

  private final InspectionItemStateStore items;

  @EventListener
  public void on(RequestUnconfirmed event) {
    if (event.kind() != RequestKind.INSPECTION_CONFIRM) {
      return;
    }
    RequestTarget target = event.target();
    if (target == null || target.kind() != TargetKind.INSPECTION) {
      // 점검 확인 요청은 늘 점검을 가리킨다(InspectionItemStateStore.confirmRequest). 아니면 기록이 어긋났다
      throw new IllegalStateException("점검 확인 요청의 대상이 점검이 아니에요: " + event.responseRequestId());
    }
    items.markUnconfirmed(event.roomRecordId(), target.id(), event.requestedBySide());
  }
}
