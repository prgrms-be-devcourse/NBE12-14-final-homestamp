package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.InAppKind;
import java.time.Instant;
import java.util.UUID;

/**
 * 알림 목록 한 줄({@code GET /api/me/notifications}, 06 NOTI-7). 문구는 담지 않는다: 화면이 {@code kind}·{@code
 * topic}으로 08의 문구를 고른다. 이름·사유 글도 저장하지 않는다(#116).
 *
 * @param id 알림 ID(읽음 표시에 씀)
 * @param kind 응답 필요·알려 줌·서비스 안내
 * @param topic 알려 줌·서비스 안내의 주제({@code InAppTopic} 이름). 응답 필요면 null. 이 앱이 모르는 값(뒤 버전이 더한 주제)도 그대로 주고
 *     화면은 기본 문구로 보인다
 * @param roomRecordId 호실 알림이면 그 호실, 계정 알림이면 null
 * @param target 누르면 이동할 기록. 없거나 대상 종류를 이 앱이 모르면 null(이동 없음)
 * @param parent 대상이 속한 상위 기록. 대상이 진행 기록·지불이면 그 수리 건, 그 밖에는 null. 홈 {@code toAnswer}의 {@code
 *     parent}와 같은 규칙이고 {@code respond}가 채운다(notification은 도메인을 부르지 않음, 09). 화면은 이 기록 상세로 간다(#801)
 * @param createdAt 만든 시각
 * @param read 읽었으면 true(읽음은 응답이 아님)
 * @param count 하루 묶음 알림이면 그날 모인 수(NOTI-7b), 아니면 null
 */
public record InAppNotificationView(
    UUID id,
    InAppKind kind,
    String topic,
    UUID roomRecordId,
    RequestTarget target,
    RequestTarget parent,
    Instant createdAt,
    boolean read,
    Integer count) {

  /** 상위 기록만 바꾼 줄. */
  public InAppNotificationView withParent(RequestTarget parent) {
    return new InAppNotificationView(
        id, kind, topic, roomRecordId, target, parent, createdAt, read, count);
  }
}
