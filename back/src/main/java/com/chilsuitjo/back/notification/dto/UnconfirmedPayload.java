package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 미확인 처리 행동({@code MARK_UNCONFIRMED}, 서버)의 payload(decisions 2026-11-28, #392). 행동 대상은 그 요청이 가리키는
 * 기록이라 어느 요청이 미확인이 됐는지는 여기 둔다. 행동은 notification이 남기고, 그 기록의 도메인이 재계산({@code Replay.fold})에서 이 값을
 * 읽는다(점검이면 그 방향의 확인 기다림 항목을 상대 미확인으로).
 *
 * @param responseRequestId 미확인이 된 응답 요청. {@code action.request_id}(요청 추적 ID)와 섞이지 않게 이 이름을 쓴다
 * @param kind 요청 종류
 * @param requestedBySide 요청한 측. 답할 측은 그 반대다
 */
public record UnconfirmedPayload(
    UUID responseRequestId, RequestKind kind, PartySide requestedBySide) {

  public static final String RESPONSE_REQUEST_ID = "responseRequestId";

  public UnconfirmedPayload {
    Objects.requireNonNull(responseRequestId, "responseRequestId");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(requestedBySide, "requestedBySide");
  }

  /** 행동 기록에 넣는 모양. 값은 글자(UUID·enum 이름)라 다시 읽어도 같다. */
  public Map<String, Object> toMap() {
    return Map.of(
        RESPONSE_REQUEST_ID,
        responseRequestId.toString(),
        "kind",
        kind.name(),
        "requestedBySide",
        requestedBySide.name());
  }
}
