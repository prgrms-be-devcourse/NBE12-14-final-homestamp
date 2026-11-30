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
 * @param roomRecordId 요청이 열린 호실
 * @param kind 요청 종류
 * @param target 요청 대상(호실 기록이면 {@code ROOM_RECORD})
 * @param status {@code WAITING} 또는 {@code UNCONFIRMED}
 * @param openedAt 요청을 처음 만든 시각
 * @param dueAt 미확인이 되는 기한. 아직 정해지지 않았으면 null(기다림이 시작되지 않음)
 */
public record HomeAnswer(
    UUID roomRecordId,
    RequestKind kind,
    RequestTarget target,
    RequestStatus status,
    Instant openedAt,
    Instant dueAt) {

  public static HomeAnswer of(UUID roomRecordId, RequestView request) {
    return new HomeAnswer(
        roomRecordId,
        request.kind(),
        request.target(),
        request.status(),
        request.openedAt(),
        request.dueAt());
  }
}
