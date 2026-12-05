package com.chilsuitjo.back.notification.entity;

import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.rule.InAppKind;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UuidGenerator;

/**
 * 서비스 안 알림 한 줄(05 {@code in_app_notification}). 알림함 기록이지 공식 증거의 원본이 아니다(요청 상태는 {@code
 * response_request}, 전달·열람 증거는 {@code notice}). 바뀌는 칸은 읽은 시각뿐이고 저장소의 조건부 UPDATE로만 적는다(읽음은 응답이 아니라
 * 기다림·통지는 그대로, 03 K). 30일({@code notification.ttl}) 뒤 만료된다.
 */
@Entity
@Table(schema = "state", name = "in_app_notification")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InAppNotification {

  @Id
  @GeneratedValue
  @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
  private UUID id;

  @Column(name = "room_record_id", updatable = false)
  private UUID roomRecordId;

  @Column(name = "member_id", nullable = false, updatable = false)
  private UUID memberId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private InAppKind kind;

  /**
   * 주제의 원본 글자. 이 앱이 모르는 값(뒤 버전이 더한 주제를 되돌린 앱이 읽는 경우)도 그대로 읽어 목록 전체가 실패하지 않게 문자열로 둔다. 쓰기는 {@link
   * #ofTopic}의 {@link InAppTopic}과 DB CHECK로만 하고 고치지 않는다({@code updatable = false}).
   */
  @Column(name = "topic", updatable = false)
  private String topicCode;

  @Column(name = "response_request_id", updatable = false)
  private UUID responseRequestId;

  /** 응답 필요 알림이 증거가 되는 통지({@code notice}, {@code IN_APP}). 응답 필요면 늘 있고 그 밖에는 없다(V18). */
  @Column(name = "notice_id", updatable = false)
  private UUID noticeId;

  /** 이동할 대상 종류의 원본 글자. 주제와 같은 까닭으로 문자열로 읽는다({@link #topicCode}). */
  @Column(name = "target_kind", updatable = false)
  private String targetKindCode;

  @Column(name = "target_id", updatable = false)
  private UUID targetId;

  /** 하루 묶음 알림이면 그 키({@code <주제>:<호실>:<날짜>}), 아니면 null. 묶음 줄은 저장소의 upsert로만 만든다(NOTI-7b). */
  @Column(name = "group_key", updatable = false)
  private String groupKey;

  /** 하루 묶음 알림이면 그날 모인 수(1 이상), 아니면 null. 늘리는 것은 저장소의 upsert다. */
  @Column(name = "group_count", updatable = false)
  private Integer groupCount;

  @Column(name = "read_at")
  private Instant readAt;

  @Column(name = "expires_at", nullable = false, updatable = false)
  private Instant expiresAt;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Version private long version;

  private InAppNotification(
      UUID memberId,
      UUID roomRecordId,
      InAppKind kind,
      InAppTopic topic,
      UUID responseRequestId,
      UUID noticeId,
      TargetKind targetKind,
      UUID targetId,
      Instant createdAt,
      Instant expiresAt) {
    this.noticeId = noticeId;
    this.memberId = Objects.requireNonNull(memberId, "memberId");
    this.roomRecordId = roomRecordId;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.topicCode = topic == null ? null : topic.name();
    this.responseRequestId = responseRequestId;
    this.targetKindCode = targetKind == null ? null : targetKind.name();
    this.targetId = targetId;
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    if (!expiresAt.isAfter(createdAt)) {
      throw new IllegalArgumentException("만료는 만든 시각 뒤여야 해요");
    }
  }

  /**
   * 주제가 있는 알림(알려 줌·서비스 안내). {@code responseRequestId}는 미확인 알림만 남긴다(그 밖에는 null). 미확인 알림({@code
   * REQUEST_UNCONFIRMED})이 그 요청의 혼자 진행 이유를 목록에서 보이게 한다(#868). 읽음 처리는 응답 필요 알림만 요청을 보므로({@code kind
   * = RESPONSE}) 이 칸으로 열람이 생기지 않는다.
   */
  public static InAppNotification ofTopic(
      UUID memberId,
      UUID roomRecordId,
      InAppTopic topic,
      UUID responseRequestId,
      TargetKind targetKind,
      UUID targetId,
      Instant createdAt,
      Instant expiresAt) {
    Objects.requireNonNull(topic, "topic");
    return new InAppNotification(
        memberId,
        roomRecordId,
        topic.kind(),
        topic,
        responseRequestId,
        null,
        targetKind,
        targetId,
        createdAt,
        expiresAt);
  }

  /**
   * 응답 필요 알림(03 K "응답 필요", NOTI-1). 주제 없이 응답 요청이 무슨 알림인지 정한다(V16 {@code ck_in_app_topic_kind}). 이동할
   * 대상은 그 요청의 대상이다(호실 기록 자체가 대상이면 그 호실 기록). 알림을 읽으면 {@code noticeId}의 통지 하나만 열람이 된다(같은 요청의 첫
   * 통지·재통지를 섞지 않음, V18).
   */
  public static InAppNotification ofResponse(
      UUID memberId,
      UUID roomRecordId,
      UUID responseRequestId,
      UUID noticeId,
      TargetKind targetKind,
      UUID targetId,
      Instant createdAt,
      Instant expiresAt) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(responseRequestId, "responseRequestId");
    Objects.requireNonNull(noticeId, "noticeId");
    return new InAppNotification(
        memberId,
        roomRecordId,
        InAppKind.RESPONSE,
        null,
        responseRequestId,
        noticeId,
        targetKind,
        targetId,
        createdAt,
        expiresAt);
  }

  public boolean isRead() {
    return readAt != null;
  }

  /** 이 앱이 아는 주제. 주제가 없거나(응답 필요) 이 앱이 모르는 값이면 null. */
  public InAppTopic getTopic() {
    return known(InAppTopic.class, topicCode);
  }

  /** 이 앱이 아는 이동할 대상 종류. 대상이 없거나 이 앱이 모르는 값이면 null(이동을 열지 않음). */
  public TargetKind getTargetKind() {
    return known(TargetKind.class, targetKindCode);
  }

  private static <E extends Enum<E>> E known(Class<E> type, String code) {
    if (code == null) {
      return null;
    }
    for (E value : type.getEnumConstants()) {
      if (value.name().equals(code)) {
        return value;
      }
    }
    return null;
  }
}
