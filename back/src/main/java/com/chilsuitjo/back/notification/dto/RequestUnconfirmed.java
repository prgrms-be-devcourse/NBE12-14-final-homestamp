package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.Objects;
import java.util.UUID;

/**
 * 확인 요청이 미확인이 됐다(K-11, #370 A-10 합의 모양). 미확인 처리({@code MARK_UNCONFIRMED})를 남기는 트랜잭션 안에서 동기로 낸다:
 * 리스너가 실패하면 미확인 전환·행동·알림이 모두 되돌아간다. 거주 종료 요청은 room({@code RoomEndUnconfirmedListener})이 듣고 거주 종료를
 * 적용한다(A-10). 점검 자동 잠김은 그 종류를 켤 때 붙는다.
 *
 * @param target 요청의 대상. 호실 기록 자체가 대상이면 그 호실 기록
 */
public record RequestUnconfirmed(
    UUID responseRequestId,
    UUID roomRecordId,
    RequestKind kind,
    RequestTarget target,
    PartySide requestedBySide) {

  public RequestUnconfirmed {
    Objects.requireNonNull(responseRequestId, "responseRequestId");
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(requestedBySide, "requestedBySide");
  }
}
