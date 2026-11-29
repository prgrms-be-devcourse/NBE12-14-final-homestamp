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

  @Enumerated(EnumType.STRING)
  @Column(updatable = false)
  private InAppTopic topic;

  @Column(name = "response_request_id", updatable = false)
  private UUID responseRequestId;

  /** 응답 필요 알림이 증거가 되는 통지({@code notice}, {@code IN_APP}). 응답 필요면 늘 있고 그 밖에는 없다(V18). */
  @Column(name = "notice_id", updatable = false)
  private UUID noticeId;

  @Enumerated(EnumType.STRING)
  @Column(name = "target_kind", updatable = false)
  private TargetKind targetKind;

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
    this.topic = topic;
    this.responseRequestId = responseRequestId;
    this.targetKind = targetKind;
    this.targetId = targetId;
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    if (!expiresAt.isAfter(createdAt)) {
      throw new IllegalArgumentException("만료는 만든 시각 뒤여야 해요");
    }
  }

  /** 주제가 있는 알림(알려 줌·서비스 안내). */
  public static InAppNotification ofTopic(
      UUID memberId,
      UUID roomRecordId,
      InAppTopic topic,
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
        null,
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
}
