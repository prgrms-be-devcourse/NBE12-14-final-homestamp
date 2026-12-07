package com.chilsuitjo.back.notification.entity;

import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeFailureCause;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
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
 * 통지 한 건({@code state.notice}, 05 2-9, C 테이블). 받는 사람 한 명에게 보내는 알림 하나이고, 문자 한 통은 아웃박스 줄이 맡는다.
 *
 * <p>번호·이름·본문은 담지 않는다. 번호는 보낼 때 {@code RecipientDirectory}로 읽는다(05 {@code outbox} "번호를 복사하지 않음").
 */
@Entity
@Table(schema = "state", name = "notice")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notice {

  @Id
  @GeneratedValue
  @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
  private UUID id;

  @Column(name = "room_record_id", nullable = false, updatable = false)
  private UUID roomRecordId;

  @Column(name = "response_request_id", updatable = false)
  private UUID responseRequestId;

  @Column(name = "link_id", updatable = false)
  private UUID linkId;

  @Column(name = "recipient_party_id", nullable = false, updatable = false)
  private UUID recipientPartyId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private NoticeKind kind;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private NoticeChannel channel;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private NoticeStatus status;

  @Column(name = "sent_at")
  private Instant sentAt;

  @Column(name = "delivered_at")
  private Instant deliveredAt;

  @Column(name = "viewed_at")
  private Instant viewedAt;

  @Column(name = "failed_at")
  private Instant failedAt;

  /**
   * 최종 실패의 원인이 받는 사람 탓이 아닐 때만 있다(05 {@code failure_cause}, #588). 문자가 가지 않음(03 1-1 ⑤)의 근거와 다시 보내기
   * 횟수를 가른다. 전달 결과 조회가 실패로 끝낼 때만 적는다.
   */
  @Enumerated(EnumType.STRING)
  @Column(name = "failure_cause")
  private NoticeFailureCause failureCause;

  /**
   * 보내기 전에 취소한 시각(Q9, V22). {@link #markCancelled}가 실제로 바꿀 때 한 번만 적는다. 이 칸 전에 취소된 행은 비어 있다(시각을 만들지
   * 않음).
   */
  @Column(name = "cancelled_at")
  private Instant cancelledAt;

  /** 솔라피 messageId. 결과 모름이면 비어 있고 전달 결과 조회가 묶음 ID로 찾는다. */
  @Column(name = "provider_message_id")
  private String providerMessageId;

  /** 같은 문자 한 통으로 나간 통지의 대표. 혼자 나가면 자기 자신. 보낼 때 채운다. */
  @Column(name = "batch_lead_id")
  private UUID batchLeadId;

  @Column(name = "next_poll_at")
  private Instant nextPollAt;

  @Column(name = "delivery_poll_token")
  private UUID deliveryPollToken;

  @Column(name = "delivery_poll_started_at")
  private Instant deliveryPollStartedAt;

  @Column(name = "delivery_poll_protected_until")
  private Instant deliveryPollProtectedUntil;

  /**
   * 전달 확인 기한: 결과 없이 기다리는 마지막 시각. 보낼 때({@link #markSent}) 한 번 정하고 바꾸지 않는다. 설정({@code
   * delivery.unknown-after})을 바꿔도 이미 보낸 통지의 기한은 그대로다(06 0-1). 보내기 전에는 비어 있다.
   */
  @Column(name = "delivery_check_due_at")
  private Instant deliveryCheckDueAt;

  /** 보낼 예정 시각(모으기·밤 보류·한도 미룸). */
  @Column(name = "scheduled_for")
  private Instant scheduledFor;

  /**
   * 이 통지가 다시 보낸 통지면 최종 실패한 원래 통지(06 NOTI-6, V25). 다시 보낸 통지는 다시 보내지 않는다(통지마다 한 번, 그것도 실패하면 "문자가 가지
   * 않음"). 만든 뒤 바뀌지 않는다.
   */
  @Column(name = "resend_of_notice_id", updatable = false)
  private UUID resendOfNoticeId;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Version private long version;

  public Notice(
      UUID roomRecordId,
      UUID responseRequestId,
      UUID linkId,
      UUID recipientPartyId,
      NoticeKind kind,
      NoticeChannel channel,
      Instant scheduledFor,
      Instant createdAt) {
    this.roomRecordId = Objects.requireNonNull(roomRecordId, "roomRecordId");
    this.responseRequestId = responseRequestId;
    this.linkId = linkId;
    this.recipientPartyId = Objects.requireNonNull(recipientPartyId, "recipientPartyId");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.channel = Objects.requireNonNull(channel, "channel");
    this.status = NoticeStatus.REQUESTED;
    this.scheduledFor = scheduledFor;
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
  }

  /**
   * 최종 실패한 문자 통지를 다시 보내는 새 통지(06 NOTI-6b, 03 K "최종 실패 → 발송 요청됨"은 같은 요청의 새 통지). 받는 자리·요청·링크·종류는 원래
   * 통지와 같고 발송 요청됨에서 시작한다. 다시 보낼 수 있는지는 부르는 쪽이 본다({@link #isResendable}).
   */
  public static Notice resendOf(Notice failed, Instant now) {
    if (!failed.isResendable()) {
      throw new IllegalStateException("다시 보낼 수 없는 통지예요: " + failed.getId());
    }
    Notice next =
        new Notice(
            failed.roomRecordId,
            failed.responseRequestId,
            failed.linkId,
            failed.recipientPartyId,
            failed.kind,
            NoticeChannel.SMS,
            now,
            now);
    next.resendOfNoticeId = Objects.requireNonNull(failed.id, "failed.id");
    return next;
  }

  /** 다시 보낸 통지인가. */
  public boolean isResend() {
    return resendOfNoticeId != null;
  }

  /**
   * 통지 자체로 다시 보낼 수 있나: 응답 요청에 걸린 문자 통지가 최종 실패했다. 다시 보낸 통지를 또 보낼 수 있는지(묶음 전체 두 번, #588)·이미 다시
   * 보냈는지·요청과 받는 사람이 지금도 맞는지는 부르는 쪽({@code NoticeResendEligibility})이 본다. 보내기 전 취소({@code
   * CANCELLED})는 대상이 아니다(03 K).
   */
  public boolean isResendable() {
    return channel == NoticeChannel.SMS
        && status == NoticeStatus.FAILED
        && responseRequestId != null;
  }

  /** 보내기 전에 남긴 묶음을 지운다: 업체가 받지 않아 줄이 대기로 돌아갔다(다음 시도는 다른 묶음일 수 있음). 발송 요청됨일 때만. */
  public void leaveBatch() {
    if (status == NoticeStatus.REQUESTED) {
      this.batchLeadId = null;
    }
  }

  /**
   * 업체가 받았다(보냄) 또는 결과를 모른다(보낸 것으로 봄, 04 4-2). 첫 조회 시각과 전달 확인 기한은 설정을 읽은 작업자가 보낸 시각 기준으로 정해 넘긴다. 기한은
   * 여기서만 정해지고 뒤의 조회·설정 변경으로 바뀌지 않는다(이미 보낸 통지는 그대로 둠).
   */
  public void markSent(
      String providerMessageId, Instant at, Instant firstPollAt, Instant deliveryCheckDueAt) {
    markSent(providerMessageId, at, firstPollAt, deliveryCheckDueAt, null);
  }

  /**
   * 문자 모으기로 다른 통지와 한 통으로 보냈다(NOTI-1). {@code batchLeadId}는 그 문자를 이끈 통지의 ID로, 업체 사용자 정의 칸에 넣은 값이다.
   * 같은 묶음의 통지는 같은 업체 메시지 ID·묶음 ID라 전달 결과가 함께 적힌다(04 4-2). 통지마다 따로 적히므로 한 통지의 전달이 다른 요청의 응답이 되지는
   * 않는다.
   */
  public void markSent(
      String providerMessageId,
      Instant at,
      Instant firstPollAt,
      Instant deliveryCheckDueAt,
      UUID batchLeadId) {
    if (status != NoticeStatus.REQUESTED) {
      return;
    }
    Objects.requireNonNull(at, "at");
    Objects.requireNonNull(firstPollAt, "firstPollAt");
    Objects.requireNonNull(deliveryCheckDueAt, "deliveryCheckDueAt");
    if (!deliveryCheckDueAt.isAfter(at)) {
      throw new IllegalArgumentException("전달 확인 기한은 보낸 시각보다 뒤여야 해요");
    }
    if (!firstPollAt.isAfter(at)) {
      throw new IllegalArgumentException("첫 전달 결과 조회 시각은 보낸 시각보다 뒤여야 해요");
    }
    if (firstPollAt.isAfter(deliveryCheckDueAt)) {
      throw new IllegalArgumentException("첫 전달 결과 조회 시각은 전달 확인 기한을 넘을 수 없어요");
    }
    this.status = NoticeStatus.SENT;
    this.sentAt = at;
    this.providerMessageId = providerMessageId;
    // 넘긴 값이 없으면(멈춘 줄 복구 등) 보내기 전에 남긴 묶음을 그대로 둔다(NOTI-1). 그것도 없으면 혼자 보낸 문자다
    this.batchLeadId =
        batchLeadId != null ? batchLeadId : this.batchLeadId != null ? this.batchLeadId : id;
    this.nextPollAt = firstPollAt;
    this.deliveryCheckDueAt = deliveryCheckDueAt;
  }

  /** 최종 실패(업체가 거절, 업체에 닿지 못한 채 3일). 보낸 측이 한 번 다시 보낼 수 있다(05 {@code notice}, 03 1-1). */
  public void markFailed(Instant at) {
    markFailed(at, null);
  }

  /**
   * {@link #markFailed(Instant)}와 같고, 받는 사람 탓이 아닌 원인이면 함께 남긴다(#588). 업체에 한 번도 접수되지 않은 채 다시 시도를 포기한
   * 통지는 {@link NoticeFailureCause#OPERATIONAL_SUSPECTED}다: 문자가 가지 않음(03 1-1 ⑤)의 근거가 아니고 다시 보내기 횟수는
   * 그대로다.
   */
  public void markFailed(Instant at, NoticeFailureCause cause) {
    if (status != NoticeStatus.REQUESTED) {
      return;
    }
    this.status = NoticeStatus.FAILED;
    this.failedAt = at;
    this.failureCause = cause;
  }

  /**
   * 밤 보류나 하루 한도로 보낼 시각을 미뤘다(05 {@code scheduled_for}). 보내기 전({@code REQUESTED})에만 적는다. 상태는 그대로라
   * 실패·무응답이 아니다.
   */
  public void deferTo(Instant at) {
    if (status == NoticeStatus.REQUESTED) {
      this.scheduledFor = Objects.requireNonNull(at, "at");
    }
  }

  /**
   * 보내기 전에 취소했다(#100 U2, 번호를 고쳐 다시 초대). 다른 전이처럼 발송 요청됨({@code REQUESTED})에서만 바뀌고, 그 밖이면 그대로 둔다.
   * 바뀌었는지를 돌려준다.
   *
   * <p>문자 줄({@link Outbox#markCancelled})이 실제로 취소된 경우에만 같은 트랜잭션에서 함께 부른다. 취소는 전달이 아니므로 전달·열람 시각을
   * 채우지 않고, 응답 요청의 {@code first_notified_at}도 건드리지 않는다. 취소 시각은 이번에 바꿀 때만 적고(Q9), 이미 끝난 통지에 다시 불러도
   * 바뀌지 않는다. 취소 이유는 원인 행동 기록(번호 고치기)과 {@code link.invalidated_at}이 원본이라 칸을 두지 않는다.
   *
   * @param at 취소한 서버 시각(번호 고치기는 그 요청의 행동 시각, 작업자는 그때의 시각)
   */
  public boolean markCancelled(Instant at) {
    Objects.requireNonNull(at, "at");
    if (status != NoticeStatus.REQUESTED) {
      return false;
    }
    this.status = NoticeStatus.CANCELLED;
    this.cancelledAt = at;
    return true;
  }

  /**
   * 밤 보류·한도로 보낼 시각을 미뤘나(06 NOTI-4b "아침에 보낼게요"). 발송 요청됨 문자 통지만 본다. 문자 통지는 만들 때 보낼 예정 시각이 만든 시각과 같고
   * 미루기({@link #deferTo})만 그것을 뒤로 옮긴다. 미룬 시각이 {@code now} 뒤일 때만 미룸이다: 그 아침이 와 보내는 중(다시 시도 포함)이면 이미
   * 그 아침이라 "아침에 보낼게요"가 틀린 약속이 되므로 미룸이 아니다(#538 리뷰). 업체 실패 뒤 다시 시도하다 밤·한도에 걸린 문자는 기준을 옮기지 않아(작업자
   * {@code hold}) 미룸이 아니다. 문자 모으기가 보낼 예정 시각을 옮기게 되면 이 판정을 다시 본다.
   */
  public boolean isDeferred(Instant now) {
    return status == NoticeStatus.REQUESTED
        && channel == NoticeChannel.SMS
        && scheduledFor != null
        && scheduledFor.isAfter(createdAt)
        && scheduledFor.isAfter(now);
  }

  /**
   * 전달 결과 조회 대상으로 가져가면서 다음에 물을 시각을 옮긴다(#120). 잠근 트랜잭션 안에서 부르고, 커밋하면 다른 작업자는 그 시각까지 이 통지를 가져가지 않는다.
   * 보낸(SENT) 통지만 바뀌고, 이미 끝난 통지는 그대로 둔다.
   */
  public void scheduleNextPoll(Instant at) {
    Objects.requireNonNull(at, "at");
    if (status != NoticeStatus.SENT) {
      return;
    }
    this.nextPollAt = at;
  }

  /** 조회 예약과 세대를 원자적으로 저장한다. 실제 조회 시작은 별도 트랜잭션에서 기록한다. */
  public void claimDeliveryPoll(UUID token, Instant next) {
    if (status != NoticeStatus.SENT) {
      return;
    }
    this.deliveryPollToken = Objects.requireNonNull(token, "token");
    this.deliveryPollStartedAt = null;
    this.deliveryPollProtectedUntil = null;
    scheduleNextPoll(next);
  }

  /** 조회 batch를 DB에서 논리적으로 활성화할 때 호출한다. 전체 batch가 공유하는 논리 시작 시각을 받으며, 회수된 세대라면 조회하지 않는다. */
  public boolean startDeliveryPoll(UUID token, Instant startedAt, Instant protectedUntil) {
    if (status != NoticeStatus.SENT
        || !Objects.equals(deliveryPollToken, token)
        || deliveryPollStartedAt != null) {
      return false;
    }
    if (!protectedUntil.isAfter(startedAt)) {
      throw new IllegalArgumentException("조회 보호 종료는 시작 뒤여야 해요");
    }
    deliveryPollStartedAt = startedAt;
    deliveryPollProtectedUntil = protectedUntil;
    if (nextPollAt == null || nextPollAt.isAfter(protectedUntil)) {
      nextPollAt = protectedUntil;
    }
    return true;
  }

  /**
   * 메시지 ID 없이 보낸 통지(멈춘 줄 복구, 결과 모름)에 업체에서 찾은 메시지 ID를 적는다(OPS-1). 보낸 상태이고 아직 비어 있고 이 조회가 아직 이 통지를
   * 가졌을 때만 적고, 이미 있는 ID는 바꾸지 않는다. 보낸 시각·기한·다음 조회 시각은 바꾸지 않는다.
   *
   * @return 적었으면 참
   */
  public boolean recoverMessageId(String messageId, UUID token, Instant now) {
    if (messageId == null || messageId.isBlank() || providerMessageId != null) {
      return false;
    }
    if (!ownsDeliveryPoll(token, now)) {
      return false;
    }
    this.providerMessageId = messageId;
    return true;
  }

  public boolean ownsDeliveryPoll(UUID token, Instant now) {
    return status == NoticeStatus.SENT
        && Objects.equals(deliveryPollToken, token)
        && deliveryPollStartedAt != null
        && now.isBefore(deliveryPollProtectedUntil);
  }

  /** 기한 전에 실제 시작한 조회만 기한 만료 FAILED보다 우선한다. */
  public boolean hasProtectedDeliveryPoll(Instant now, Instant deadline) {
    return deliveryPollStartedAt != null
        && deliveryPollStartedAt.isBefore(deadline)
        && now.isBefore(deliveryPollProtectedUntil);
  }

  public void finishDeliveryPoll(UUID token, Instant scheduledNextPollAt) {
    if (!Objects.equals(deliveryPollToken, token)) {
      return;
    }
    deliveryPollToken = null;
    deliveryPollStartedAt = null;
    deliveryPollProtectedUntil = null;
    nextPollAt = Objects.requireNonNull(scheduledNextPollAt, "scheduledNextPollAt");
  }

  /**
   * 업체가 전달됐다고 답했다(결과 4000, 04 4-2). 보낸(SENT) 통지만 바뀌고, 그 밖의 상태(아직 보내기 전, 이미 전달·열람·실패)는 그대로 둔다(상태는
   * 앞으로만). 더 묻지 않으므로 다음 조회 시각을 지운다.
   *
   * @param at 서버가 업체의 DELIVERED 응답을 관측한 시각. 업체가 제공한 실제 배송 시각이나 DB 저장 완료 시각과는 다르다(#124 리뷰에서 합의, 05
   *     {@code notice.delivered_at})
   */
  public void markDelivered(Instant at) {
    Objects.requireNonNull(at, "at");
    if (status != NoticeStatus.SENT) {
      return;
    }
    this.status = NoticeStatus.DELIVERED;
    this.deliveredAt = at;
    this.nextPollAt = null;
    deliveryPollToken = null;
    deliveryPollStartedAt = null;
    deliveryPollProtectedUntil = null;
  }

  /**
   * 받은 사람이 이 문자의 링크를 열었다(06 NOTI-3b, 05 4장 "집주인 링크 열람"). 보낸(SENT) 통지와 전달된(DELIVERED) 통지만
   * 열람(VIEWED)이 되고, 바뀌었는지를 돌려준다. 결과가 아직 없어도(SENT) 열었으면 전달된 것으로 보고, 더 묻지 않으므로 전달 결과 조회 칸을 지운다(늦게 온
   * 업체 결과는 SENT가 아니라 적지 않는다). 아직 보내지 않은 통지(REQUESTED), 취소·최종 실패한 통지, 이미 열람한 통지는 그대로 둔다: 이 문자가 보내지지
   * 않았거나 닿지 않은 사실을 같은 링크의 다른 문자 열람으로 덮지 않는다. {@code delivered_at}은 바꾸지 않는다(서버가 업체 조회로 확인한 시각만 담는다).
   *
   * @param at 서버가 링크 열람을 받은 시각
   */
  public boolean markViewed(Instant at) {
    Objects.requireNonNull(at, "at");
    if (status != NoticeStatus.SENT && status != NoticeStatus.DELIVERED) {
      return false;
    }
    this.status = NoticeStatus.VIEWED;
    this.viewedAt = at;
    this.nextPollAt = null;
    deliveryPollToken = null;
    deliveryPollStartedAt = null;
    deliveryPollProtectedUntil = null;
    return true;
  }

  /**
   * 회원이 서비스 안 알림을 열었다(06 NOTI-3c, 05 {@code notice} "알림 확인"). 서비스 안 알림 통지({@code IN_APP})의 {@code
   * REQUESTED}만 {@code VIEWED}가 되고 바뀌었는지를 돌려준다. {@code delivered_at}은 적지 않는다(업체가 확인한 문자 전달만 담는다).
   * 문자 통지는 이것으로 바꾸지 않는다(문자 링크를 연 증거가 아님).
   *
   * @param at 서버가 읽음 요청을 받은 시각(알림의 {@code read_at}과 같음)
   */
  public boolean markInAppViewed(Instant at) {
    Objects.requireNonNull(at, "at");
    if (channel != NoticeChannel.IN_APP || status != NoticeStatus.REQUESTED) {
      return false;
    }
    this.status = NoticeStatus.VIEWED;
    this.viewedAt = at;
    return true;
  }

  /**
   * 보낸 문자가 전달되지 않았다고 끝났다(업체의 최종 실패 결과, 또는 전달 확인 기한({@link #deliveryCheckDueAt})까지 결과 없음, 04 4-2·05
   * {@code notice}). 보낸(SENT) 통지만 바뀌고 그 밖의 상태는 그대로 둔다. 보내기 전 실패는 {@link #markFailed}다. 더 묻지 않으므로 다음
   * 조회 시각을 지운다.
   */
  public void markDeliveryFailed(Instant at) {
    markDeliveryFailed(at, null);
  }

  /**
   * {@link #markDeliveryFailed(Instant)}와 같고, 업체 결과가 받는 사람 탓이 아닌 원인이면 그 원인을 함께 남긴다(#588). 원인이 없으면
   * null.
   */
  public void markDeliveryFailed(Instant at, NoticeFailureCause cause) {
    Objects.requireNonNull(at, "at");
    if (status != NoticeStatus.SENT) {
      return;
    }
    this.status = NoticeStatus.FAILED;
    this.failedAt = at;
    this.failureCause = cause;
    this.nextPollAt = null;
    deliveryPollToken = null;
    deliveryPollStartedAt = null;
    deliveryPollProtectedUntil = null;
  }
}
