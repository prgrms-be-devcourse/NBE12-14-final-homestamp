package com.chilsuitjo.back.respond.dto;

import com.chilsuitjo.back.global.response.CursorPage;
import com.chilsuitjo.back.room.dto.RoomSummary;
import java.util.List;

/**
 * 홈 응답(06 4-2 {@code GET /api/me/home}, #369 1·2단계).
 *
 * @param toAnswer 내가 답할 것. 내 호실 전부(정산 완료·합류 전 기록 제외)에서, 오래된 것부터
 * @param stale 오래 멈춘 수리 건. 거주 중인 내 호실에서, 마지막 행동이 오래된 것부터
 * @param moneyLeft 수리비 정리가 남은 수리 건(MONEY-5). 내 호실 전부(정산 완료·합류 전 기록 제외)에서, 호실은 {@code rooms}와 같은
 *     순(새것부터), 호실 안에서는 등록 순
 * @param rooms 내 호실 목록 첫 쪽({@code GET /api/rooms}와 같은 모양·순서). 다음 쪽은 {@code GET /api/rooms}로
 */
public record HomeView(
    List<HomeAnswer> toAnswer,
    List<HomeStale> stale,
    List<HomeMoney> moneyLeft,
    CursorPage<RoomSummary> rooms) {

  public HomeView {
    toAnswer = List.copyOf(toAnswer);
    stale = List.copyOf(stale);
    moneyLeft = List.copyOf(moneyLeft);
  }
}
