package com.chilsuitjo.back.respond.dto;

import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * 홈 "내가 답할 것" 한 줄(06 4-2 {@code GET /api/me/home} {@code toAnswer}, #369). 1단계에는 대상 제목이 없다(#370
 * B-3): 화면은 종류 문구와 호실 별칭을 보이고 누르면 대상 상세로 간다.
 *
 * @param requestId 요청 ID. 화면이 이 줄을 그린 뒤 {@code POST /api/rooms/{id}/requests/shown}에 넣는다(06 4-1,
 *     #471). 그리기 전이나 API가 실패했을 때는 넣지 않는다
 * @param roomRecordId 요청이 열린 호실
 * @param kind 요청 종류
 * @param target 요청 대상(호실 기록이면 {@code ROOM_RECORD})
 * @param parent 대상이 속한 기록. 대상이 진행 기록(바뀐 상황 확인)이면 그 수리 건이고, 그 밖에는 null이다. 화면은 이 기록의 상세로 가서 답한다 (진행
 *     기록 자체의 화면은 없음, #510)
 * @param status {@code WAITING} 또는 {@code UNCONFIRMED}
 * @param openedAt 요청을 처음 만든 시각
 * @param dueAt 미확인이 되는 기한. 아직 정해지지 않았으면 null(기다림이 시작되지 않음)
 */
public record HomeAnswer(
    UUID requestId,
    UUID roomRecordId,
    RequestKind kind,
    RequestTarget target,
    RequestTarget parent,
    RequestStatus status,
    Instant openedAt,
    Instant dueAt) {

  public static HomeAnswer of(UUID roomRecordId, RequestView request, RequestTarget parent) {
    return new HomeAnswer(
        request.requestId(),
        roomRecordId,
        request.kind(),
        request.target(),
        parent,
        request.status(),
        request.openedAt(),
        request.dueAt());
  }
}
