package com.chilsuitjo.back.notification.rule;

import java.util.Objects;
import java.util.UUID;

/**
 * 재통지 행동({@code RENOTIFY})의 상태 값: 호실을 잠근 뒤 정한 재통지 하나(받는 자리·채널·링크). {@code RenotifyStateStore.load}가
 * 만들고 {@code save}가 이대로 통지를 넣는다. 행동은 하나이고 채널마다 통지 줄이 하나씩 생긴다(SV-25).
 *
 * @param linkId 문자 재통지에 담을 링크. 연결 전 자리면 그 자리에 닿은 요청·초대 통지의 링크(없었으면 null), 연결 회원이면 null
 * @param recipientMemberId 연결 회원이면 그 회원(서비스 안 알림을 받음), 연결 전 자리면 null
 * @param sms 문자도 낸다. 연결 전 자리는 늘 참, 연결 회원은 문자를 켰고 번호가 수신 거부 목록에 없을 때만 참
 * @param reachedOnCreate 서비스 안 알림을 만든 시각을 재통지가 닿은 시각으로 본다. 문자를 끈 회원만 참(03 1-1 "재통지도 서비스 안 알림으로")
 */
public record RenotifyPlan(
    UUID roomRecordId,
    UUID requestId,
    UUID recipientPartyId,
    UUID linkId,
    UUID recipientMemberId,
    boolean sms,
    boolean reachedOnCreate) {

  public RenotifyPlan {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(requestId, "requestId");
    Objects.requireNonNull(recipientPartyId, "recipientPartyId");
    if (recipientMemberId == null && (!sms || reachedOnCreate)) {
      throw new IllegalArgumentException("연결 전 자리는 문자로만 재통지해요");
    }
    if (reachedOnCreate && sms) {
      throw new IllegalArgumentException("문자를 보내면 알림 생성을 도달로 보지 않아요");
    }
  }

  /** 연결 전(초대된) 자리: 지금처럼 문자 한 통(링크 포함)만 낸다. */
  public static RenotifyPlan invited(
      UUID roomRecordId, UUID requestId, UUID recipientPartyId, UUID linkId) {
    return new RenotifyPlan(roomRecordId, requestId, recipientPartyId, linkId, null, true, false);
  }

  /** 연결 회원: 서비스 안 알림이 늘 가고, 문자는 받기로 했을 때만 같이 간다. */
  public boolean connected() {
    return recipientMemberId != null;
  }
}
