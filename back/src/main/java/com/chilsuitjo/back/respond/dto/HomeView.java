package com.chilsuitjo.back.respond.dto;

import com.chilsuitjo.back.global.response.CursorPage;
import com.chilsuitjo.back.room.dto.RoomSummary;
import java.util.List;

/**
 * 홈 응답 1단계(06 4-2 {@code GET /api/me/home}, #369). 돈이 남은 건({@code moneyLeft})은 2단계라 칸이 없다: 화면은 칸이
 * 없으면 돈 카드를 숨긴다. 아직 만들지 않은 칸은 {@code null}·빈 배열로도 내보내지 않는다.
 *
 * @param toAnswer 내가 답할 것. 내 호실 전부(정산 완료·합류 전 기록 제외)에서, 오래된 것부터
 * @param stale 오래 멈춘 수리 건. 거주 중인 내 호실에서, 마지막 행동이 오래된 것부터
 * @param rooms 내 호실 목록 첫 쪽({@code GET /api/rooms}와 같은 모양·순서). 다음 쪽은 {@code GET /api/rooms}로
 */
public record HomeView(
    List<HomeAnswer> toAnswer, List<HomeStale> stale, CursorPage<RoomSummary> rooms) {

  public HomeView {
    toAnswer = List.copyOf(toAnswer);
    stale = List.copyOf(stale);
  }
}
