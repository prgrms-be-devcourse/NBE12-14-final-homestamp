package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.notification.dto.RequestUnconfirmed;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.room.repository.RoomEndStateStore;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 집주인 측 거주 종료 요청이 미확인이 되면 거주 종료를 적용한다(03 A "응답이 없으면 미확인 뒤 적용", 06 ROOM-9d, #370 A-10).
 * notification이 room을 부르지 않도록(09 3장) D 미확인 작업자가 내는 이벤트를 듣는다.
 *
 * <p>같은 트랜잭션의 동기 {@code @EventListener}다: 작업자의 {@code MARK_UNCONFIRMED} 단계 {@code save} 안에서 돌고, 거주
 * 종료는 그 단계의 딸린 서버 행동 {@code MOVE_OUT}으로 남는다({@link RoomEndStateStore#applyUnconfirmed}). 여기서 실패하면
 * 요청의 미확인·행동·알림까지 모두 되돌아간다. 다른 종류의 요청은 보지 않는다.
 *
 * <p>미확인 작업자의 기본 종류({@code app.wait.unconfirmed-worker.kinds})에 거주 종료 요청이 있다(v0.3, A-10 (4) 조건을 통합
 * QA N7 길3에서 확인). 작업자가 켜진 환경에서만 돈다(운영 v0.2는 작업자와 거주 종료 버튼이 꺼져 있다).
 */
@Component
@RequiredArgsConstructor
public class RoomEndUnconfirmedListener {

  private final RoomEndStateStore store;

  @EventListener
  public void on(RequestUnconfirmed event) {
    if (event.kind() != RequestKind.END_REQUEST) {
      return;
    }
    store.applyUnconfirmed(event);
  }
}
