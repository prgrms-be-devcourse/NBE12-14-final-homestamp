package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.InAppKind;
import com.chilsuitjo.back.notification.rule.SoloReason;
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
 * @param endedAt 거주 종료 안내({@code RESIDENCE_ENDED})에만: 그 호실의 거주 종료 시각({@code room_record.ended_at}).
 *     알림 시각은 같은 요청에서 조금 뒤에 찍혀 한국 자정을 넘으면 날짜가 달라질 수 있어 문장 날짜는 이 값으로 쓴다. 내가 당사자가 아닌 호실·다른 알림은
 *     null(#821)
 * @param autocloseDueAt 거주 종료 안내({@code RESIDENCE_ENDED})에만: 그 호실의 정산 자동 마감 예정 시각(지금 값, 호실 상세와 같은
 *     규칙). 정산 완료 뒤·내가 당사자가 아닌 호실·다른 알림은 null(#821)
 * @param closedRequestCount 거주 종료 안내에만: 내가 요청했다가 그 거주 종료로 닫힌 확인 요청 수(하자 확인·진행 상황 묻기·상황 변화 확인, 0
 *     이상). 내가 당사자가 아닌 호실·다른 알림은 null(#821)
 * @param soloReason 미확인 알림({@code REQUEST_UNCONFIRMED})에만: 미확인이 될 때 서버가 정한 그 요청의 혼자 진행 이유(예: {@code
 *     NOT_CONNECTED}면 "당시 연결 전이었어요", 03 1-4). 지금 연결 상태로 다시 정하지 않는다. 이 칸이 생기기 전 알림·이유가 지워진 요청·다른 알림은
 *     null이고 화면은 주제 문구를 쓴다(#868)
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
    Integer count,
    Instant endedAt,
    Instant autocloseDueAt,
    Integer closedRequestCount,
    SoloReason soloReason) {

  /** 상위 기록만 바꾼 줄. */
  public InAppNotificationView withParent(RequestTarget parent) {
    return new InAppNotificationView(
        id,
        kind,
        topic,
        roomRecordId,
        target,
        parent,
        createdAt,
        read,
        count,
        endedAt,
        autocloseDueAt,
        closedRequestCount,
        soloReason);
  }

  /** 거주 종료 안내의 종료 시각·마감 예정일·닫힌 건수만 바꾼 줄. */
  public InAppNotificationView withResidenceEnded(
      Instant endedAt, Instant autocloseDueAt, int closedRequestCount) {
    return new InAppNotificationView(
        id,
        kind,
        topic,
        roomRecordId,
        target,
        parent,
        createdAt,
        read,
        count,
        endedAt,
        autocloseDueAt,
        closedRequestCount,
        soloReason);
  }

  /** 미확인 이유만 바꾼 줄. */
  public InAppNotificationView withSoloReason(SoloReason soloReason) {
    return new InAppNotificationView(
        id,
        kind,
        topic,
        roomRecordId,
        target,
        parent,
        createdAt,
        read,
        count,
        endedAt,
        autocloseDueAt,
        closedRequestCount,
        soloReason);
  }
}
