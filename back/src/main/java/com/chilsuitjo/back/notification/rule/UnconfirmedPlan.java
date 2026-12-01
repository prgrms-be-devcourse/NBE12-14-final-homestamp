package com.chilsuitjo.back.notification.rule;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 미확인 처리 행동({@code MARK_UNCONFIRMED})의 상태 값: 호실을 잠근 뒤 정한 처리 하나. {@code UnconfirmedStateStore.load}가
 * 만들고 {@code save}가 이대로 바꾼다.
 *
 * @param dueAt 후보를 읽을 때의 미확인 기한(키에 넣은 값). 잠근 뒤 다르면 다른 기회라 처리하지 않는다
 * @param requesterMemberId 요청한 측 회원(미확인 알림을 받음). 없으면 알림 없음
 */
public record UnconfirmedPlan(
    UUID roomRecordId, UUID requestId, Instant dueAt, SoloReason reason, UUID requesterMemberId) {

  public UnconfirmedPlan {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(requestId, "requestId");
    Objects.requireNonNull(dueAt, "dueAt");
    Objects.requireNonNull(reason, "reason");
  }
}
