package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.InAppTopic;
import java.util.Objects;
import java.util.UUID;

/**
 * 응답이 필요 없는 서비스 안 알림 하나(05 {@code in_app_notification}, 종류 INFO·SERVICE). 읽음은 확인이 아니다(03 K). 부르는 쪽은
 * 팩토리를 쓴다. 생성자를 직접 불러도 같은 검사를 해서 틀리면 만들 때 예외다.
 *
 * <p>계정 알림은 {@link #account}, 대상 기록 없는 호실 알림은 {@link #room}이다. 대상이 있는 호실 알림은 생성자를 쓴다. 묶음(하루 묶음 키는
 * notification이 만든다)은 #116 C-1·C-4가 정해진 뒤 더한다.
 *
 * @param recipientMemberId 받는 회원
 * @param roomRecordId 호실 주제면 그 호실, 계정 주제면 null
 * @param topic 주제
 * @param target 누르면 이동할 기록. 계정 주제는 null
 * @param responseRequestId 이 알림을 만든 응답 요청. 미확인 알림({@code REQUEST_UNCONFIRMED})만 담아 목록이 그 요청의 혼자 진행
 *     이유를 보이게 한다(#868). 그 밖에는 null
 */
public record InfoCommand(
    UUID recipientMemberId,
    UUID roomRecordId,
    InAppTopic topic,
    RequestTarget target,
    UUID responseRequestId) {

  /** 응답 요청 없이 만드는 알림. */
  public InfoCommand(
      UUID recipientMemberId, UUID roomRecordId, InAppTopic topic, RequestTarget target) {
    this(recipientMemberId, roomRecordId, topic, target, null);
  }

  public InfoCommand {
    Objects.requireNonNull(recipientMemberId, "recipientMemberId");
    Objects.requireNonNull(topic, "topic");
    if (!topic.roomScoped() && (roomRecordId != null || target != null)) {
      throw new IllegalArgumentException("계정 알림에는 호실·대상이 없어요: " + topic);
    }
    if (topic.roomScoped() && roomRecordId == null) {
      throw new IllegalArgumentException("호실 알림에는 호실이 있어야 해요: " + topic);
    }
    if (responseRequestId != null && topic.dailyDigest()) {
      throw new IllegalArgumentException("하루 묶음 알림에는 응답 요청을 두지 않아요: " + topic);
    }
  }

  /** 대상 기록 없는 호실 알림. */
  public static InfoCommand room(UUID recipientMemberId, UUID roomRecordId, InAppTopic topic) {
    return new InfoCommand(recipientMemberId, roomRecordId, topic, null);
  }

  /** 계정 알림(호실·대상 없음). */
  public static InfoCommand account(UUID recipientMemberId, InAppTopic topic) {
    return new InfoCommand(recipientMemberId, null, topic, null);
  }
}
