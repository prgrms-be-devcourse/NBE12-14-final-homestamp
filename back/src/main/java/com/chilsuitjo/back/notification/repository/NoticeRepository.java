package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 네이티브 쿼리는 {@code SELECT *}가 아니라 엔티티의 열을 이름으로 적는다(#624). 열을 더하는 Migration이 도는 동안 이전 앱의 서버 준비 문장이 결과
 * 모양이 바뀌어 {@code cached plan must not change result type}으로 한 번 실패하기 때문이다. 엔티티에 열을 더하면 여기에도
 * 더한다(빠뜨리면 이 쿼리를 쓰는 테스트가 열을 못 찾아 실패한다).
 */
public interface NoticeRepository extends JpaRepository<Notice, UUID> {

  /** 작업자가 결과를 적을 때. 통지는 작업자도 바꾸는 행이라 version 대신 행 잠금으로 막는다(04 "동시에 누름"). */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT n FROM Notice n WHERE n.id = :id")
  Optional<Notice> findForUpdate(@Param("id") UUID id);

  /** 응답 요청에 걸린 통지의 호실. 잠그기 전에 읽어 호실을 먼저 잠그려고 쓴다(호실 → 통지 → 요청, 09 3장 "잠금"). 칸은 만든 뒤 바뀌지 않는다. */
  @Query("SELECT n.roomRecordId FROM Notice n WHERE n.id = :id AND n.responseRequestId IS NOT NULL")
  Optional<UUID> findRequestRoomId(@Param("id") UUID id);

  /**
   * 이 호실의 응답 요청들에 걸린 통지 중 종류가 {@code kinds}인 것(만든 순서, 같으면 ID). 호실도 함께 걸러 다른 호실의 통지는 들어가지 않는다. 잠그지
   * 않는다(읽기 전용 조회).
   */
  @Query(
      """
      SELECT n FROM Notice n
      WHERE n.roomRecordId = :roomRecordId AND n.responseRequestId IN :requestIds
        AND n.kind IN :kinds
      ORDER BY n.createdAt, n.id
      """)
  List<Notice> findForRequests(
      @Param("roomRecordId") UUID roomRecordId,
      @Param("requestIds") Collection<UUID> requestIds,
      @Param("kinds") Collection<NoticeKind> kinds);

  /**
   * 전달 결과 조회를 시작할 통지 여러 건을 ID 순서로 잠근다. 여러 통지를 잠그는 다른 곳({@link #lockByLinks}, 문자 취소)과 같은 순서라 서로 상대가
   * 잡은 행을 기다리며 멈추지 않는다. 순서는 DB의 {@code uuid} 정렬이라 Java에서 정렬하지 않는다({@link UUID#compareTo}와 다를 수 있음).
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT n FROM Notice n WHERE n.id IN :ids ORDER BY n.id")
  List<Notice> lockAllInIdOrder(@Param("ids") Collection<UUID> ids);

  /**
   * 전달 결과를 물을 시각이 된 보낸 문자를 잠가 가져온다(V1 {@code ix_notice_poll}). {@code SKIP LOCKED}라서 작업자 둘이 같은 통지를
   * 가져가지 않는다({@link OutboxRepository#lockDueSms}와 같은 방식). 트랜잭션 안에서만 부른다.
   *
   * <p>전달 확인 기한({@code delivery_check_due_at})이 없는 줄은 가져가지 않는다. 기한은 보낼 때 정해 저장하는 값이라 없으면 결과 없음을 언제
   * 실패로 볼지 알 수 없다. 지금 설정으로 기한을 지어내거나 실패로 끝내지 않고 그대로 둔다(기한 칸이 생기기 전에 보냈거나 이전 버전 앱이 적은 줄, {@link
   * #countSentWithoutDeliveryCheckDue}로 센다).
   */
  @Query(
      value =
          """
          SELECT id, room_record_id, response_request_id, link_id, recipient_party_id, kind, channel,
            status, sent_at, delivered_at, viewed_at, failed_at, failure_cause, cancelled_at, provider_message_id,
            batch_lead_id, next_poll_at, delivery_poll_token, delivery_poll_started_at,
            delivery_poll_protected_until, delivery_check_due_at, scheduled_for, resend_of_notice_id,
            created_at, version
          FROM state.notice
          WHERE status = 'SENT' AND next_poll_at <= :now AND delivery_check_due_at IS NOT NULL
          ORDER BY next_poll_at
          LIMIT :limit
          FOR UPDATE SKIP LOCKED
          """,
      nativeQuery = true)
  List<Notice> lockDuePolls(@Param("now") Instant now, @Param("limit") int limit);

  /** 전달 확인 기한 없이 보낸(SENT) 상태인 통지 수. 전달 결과 작업자가 가져가지 않는 줄이라 운영이 알 수 있게 켜질 때 센다. */
  @Query(
      value =
          "SELECT count(*) FROM state.notice WHERE status = 'SENT' AND delivery_check_due_at IS NULL",
      nativeQuery = true)
  long countSentWithoutDeliveryCheckDue();

  /**
   * 보낸(SENT) 통지 가운데 다음 조회 시각이 {@code before} 이전인 것의 수. 결과 조회 작업자가 돌면 가져갈 때 다음 시각을 옮기므로 거의 0이고, 작업자가
   * 멈추면 늘어난다 ({@code DeliveryPollBacklog}, 부분 인덱스 {@code ix_notice_poll}). 작업자가 가져가는 줄({@link
   * #lockDuePolls})과 같게 기한 없는 줄은 뺀다.
   */
  @Query(
      value =
          "SELECT count(*) FROM state.notice WHERE status = 'SENT' AND next_poll_at < :before"
              + " AND delivery_check_due_at IS NOT NULL",
      nativeQuery = true)
  long countPollOverdue(@Param("before") Instant before);

  /**
   * 이 링크로 보낸 문자 통지 가운데 상태가 {@code status}이고 {@code at} 이전에 보낸 것의 ID(ID 순서). 잠그지 않는다(링크 열람의 최근 열람 예외
   * 판단, {@code NoticeWaitStart#unviewedSent}).
   */
  @Query(
      """
      SELECT n.id FROM Notice n
      WHERE n.roomRecordId = :roomRecordId AND n.linkId = :linkId AND n.channel = :channel
        AND n.status = :status AND n.sentAt <= :at
      ORDER BY n.id
      """)
  List<UUID> findSentIdsByLink(
      @Param("roomRecordId") UUID roomRecordId,
      @Param("linkId") UUID linkId,
      @Param("channel") NoticeChannel channel,
      @Param("status") NoticeStatus status,
      @Param("at") Instant at);

  /**
   * 이 호실에서 넘겨받은 링크를 가리키는 문자 통지를 모두 잠근다(#100 U2 취소). 상태로 거르지 않는다: 문자 줄이 {@code PENDING}인데 통지가 {@code
   * REQUESTED}가 아닌 이상한 조합도 찾아야 해서다. 작업자가 결과를 적을 때와 같이 통지를 문자 줄보다 먼저 잠그고, 여러 행은 ID 순서로 잠근다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      SELECT n FROM Notice n
      WHERE n.roomRecordId = :roomRecordId AND n.linkId IN :linkIds AND n.channel = :channel
      ORDER BY n.id
      """)
  List<Notice> lockByLinks(
      @Param("roomRecordId") UUID roomRecordId,
      @Param("linkIds") Collection<UUID> linkIds,
      @Param("channel") NoticeChannel channel);

  /**
   * 이 요청에 걸린 문자 통지 중 상태가 {@code statuses}인 것의 링크 ID(아직 닿지 않은 통지가 쓸 수 있는 문자인지 볼 때). 링크가 없는 통지는
   * {@code null}로 들어간다. 서비스 안 알림 통지({@code IN_APP})는 링크가 없고 {@code REQUESTED}로 남지만 문자가 아니라 넣지 않는다.
   */
  @Query(
      "select n.linkId from Notice n where n.responseRequestId = :requestId"
          + " and n.channel = com.chilsuitjo.back.notification.rule.NoticeChannel.SMS"
          + " and n.status in :statuses")
  List<UUID> findLinkIdsByRequestAndStatusIn(
      @Param("requestId") UUID responseRequestId,
      @Param("statuses") Collection<NoticeStatus> statuses);

  /**
   * 이 호실·자리에 넣은 초대 문자({@code INVITE})의 링크 ID(상태 무관). 초대 뒤 새 기록의 요청 통지를 넣을지 볼 때 쓴다: 지금 초대 링크로 간 초대
   * 문자가 있어야 초대가 끝난 자리다({@code JpaWaitService}, v0.3 QA D-1). 잠그지 않는다(호실을 잠근 뒤 부름).
   */
  @Query(
      "select n.linkId from Notice n where n.roomRecordId = :roomRecordId"
          + " and n.recipientPartyId = :partyId"
          + " and n.kind = com.chilsuitjo.back.notification.rule.NoticeKind.INVITE")
  List<UUID> findInviteLinkIds(
      @Param("roomRecordId") UUID roomRecordId, @Param("partyId") UUID partyId);

  /**
   * 이 요청에 걸린 이 종류 통지의 링크 ID(상태 무관, 링크가 없는 통지는 {@code null}). 재통지가 지금 응답 기회의 것인지 볼 때 쓴다: 링크가 번호 고치기로
   * 무효({@code REINVITED})면 옛 기회다({@code RenotifyStateStore.check}, #370 T-2). 잠그지 않는다(호실을 잠근 뒤 부름).
   */
  @Query("select n.linkId from Notice n where n.responseRequestId = :requestId and n.kind = :kind")
  List<UUID> findLinkIdsByRequestAndKind(
      @Param("requestId") UUID responseRequestId, @Param("kind") NoticeKind kind);

  /**
   * 이 요청에 걸린 통지 중 종류가 {@code kinds}, 채널이 {@code channel}, 상태가 {@code statuses}인 것(만든 순서 거꾸로, 같으면 ID
   * 거꾸로). 재통지가 갈 자리와 링크를 고를 때 쓴다. 잠그지 않는다(호실을 잠근 뒤 부름).
   */
  @Query(
      """
      SELECT n FROM Notice n
      WHERE n.responseRequestId = :requestId AND n.kind IN :kinds AND n.channel = :channel
        AND n.status IN :statuses
      ORDER BY n.createdAt DESC, n.id DESC
      """)
  List<Notice> findByRequest(
      @Param("requestId") UUID responseRequestId,
      @Param("kinds") Collection<NoticeKind> kinds,
      @Param("channel") NoticeChannel channel,
      @Param("statuses") Collection<NoticeStatus> statuses);

  /** 이 요청에서 이 자리가 서비스 안 알림 통지를 이미 열었나(NOTI-3c). 열었으면 보낸 측의 한 줄은 "열어 봤어요"다(NoticeLine). */
  @Query(
      """
      SELECT COUNT(n) > 0 FROM Notice n
      WHERE n.responseRequestId = :requestId AND n.recipientPartyId = :partyId
        AND n.channel = com.chilsuitjo.back.notification.rule.NoticeChannel.IN_APP
        AND n.status = com.chilsuitjo.back.notification.rule.NoticeStatus.VIEWED
      """)
  boolean existsViewedInApp(@Param("requestId") UUID requestId, @Param("partyId") UUID partyId);

  /** 이 통지를 다시 보낸 통지(06 NOTI-6). 통지마다 하나다(V25 유니크). */
  Optional<Notice> findByResendOfNoticeId(UUID resendOfNoticeId);

  /**
   * 이 요청에 이 통지보다 뒤에 만든 문자 통지가 있나(보내기 전 취소 제외). 있으면 보낸 측의 한 줄은 그 통지라(NoticeLine "마지막으로 만든 것") 앞 통지는
   * 다시 보내지 않는다.
   */
  @Query(
      """
      SELECT COUNT(n) > 0 FROM Notice n
      WHERE n.responseRequestId = :requestId AND n.channel = com.chilsuitjo.back.notification.rule.NoticeChannel.SMS
        AND n.kind IN (com.chilsuitjo.back.notification.rule.NoticeKind.REQUEST,
                       com.chilsuitjo.back.notification.rule.NoticeKind.RENOTIFY,
                       com.chilsuitjo.back.notification.rule.NoticeKind.INVITE)
        AND n.status <> com.chilsuitjo.back.notification.rule.NoticeStatus.CANCELLED
        AND (n.createdAt > :createdAt OR (n.createdAt = :createdAt AND n.id > :id))
      """)
  boolean existsLaterSms(
      @Param("requestId") UUID requestId,
      @Param("createdAt") Instant createdAt,
      @Param("id") UUID id);

  /**
   * 이 요청에 마지막으로 만든 문자 통지(보내기 전 취소 제외, 요청·재통지·초대). 보낸 측 한 줄과 같은 "마지막으로 만든 것"이다. 다시 보낸 통지가 최종
   * 실패했는지(03 1-1 ⑤)를 볼 때 쓴다.
   */
  @Query(
      """
      SELECT n FROM Notice n
      WHERE n.responseRequestId = :requestId AND n.channel = com.chilsuitjo.back.notification.rule.NoticeChannel.SMS
        AND n.kind IN (com.chilsuitjo.back.notification.rule.NoticeKind.REQUEST,
                       com.chilsuitjo.back.notification.rule.NoticeKind.RENOTIFY,
                       com.chilsuitjo.back.notification.rule.NoticeKind.INVITE)
        AND n.status <> com.chilsuitjo.back.notification.rule.NoticeStatus.CANCELLED
      ORDER BY n.createdAt DESC, n.id DESC
      LIMIT 1
      """)
  Optional<Notice> findLastSms(@Param("requestId") UUID requestId);

  /**
   * 업체를 부르기 전에 묶음을 남긴다(NOTI-1): 이 통지들의 {@code batch_lead_id}를 이끄는 통지로 둔다. 발송 요청됨인 통지만 바꾼다. 결과를 적기
   * 전에 앱이 멈추면 멈춘 줄 복구가 이 값을 그대로 둔다.
   */
  @Modifying
  @Query(
      value =
          "UPDATE state.notice SET batch_lead_id = :leadId WHERE id IN (:ids) AND status = 'REQUESTED'",
      nativeQuery = true)
  int assignBatch(@Param("ids") Collection<UUID> ids, @Param("leadId") UUID leadId);

  /** 이 통지가 이끈 문자에 담긴 같은 받는 자리의 통지 ID(이끈 통지 포함, 잠그지 않음). 혼자 보낸 문자면 자기 하나다. */
  @Query(
      value =
          "SELECT id FROM state.notice WHERE batch_lead_id = :leadId"
              + " AND recipient_party_id = :recipientPartyId",
      nativeQuery = true)
  List<UUID> findBatchMemberIds(
      @Param("leadId") UUID leadId, @Param("recipientPartyId") UUID recipientPartyId);
}
