package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.rule.OutboxKind;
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
public interface OutboxRepository extends JpaRepository<Outbox, UUID> {

  /**
   * 보낼 시각이 지난 문자 줄을 잠가 가져온다. {@code SKIP LOCKED}라서 작업자 둘(블루/그린이 겹칠 때)이 같은 줄을 가져가지 않는다(04 4-2). 트랜잭션
   * 안에서만 부른다.
   */
  @Query(
      value =
          """
          SELECT id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version
          FROM state.outbox
          WHERE status = 'PENDING' AND kind = 'SMS' AND next_attempt_at <= :now
          ORDER BY next_attempt_at
          LIMIT :limit
          FOR UPDATE SKIP LOCKED
          """,
      nativeQuery = true)
  List<Outbox> lockDueSms(@Param("now") Instant now, @Param("limit") int limit);

  /**
   * 이 통지가 응답 요청에 걸린 요청·재통지 문자인데 그 요청이 이미 기다림({@code WAITING})이 아닌가(#677 1번). 초대 문자({@code
   * INVITE}·{@code SETTLEMENT_INVITE})는 요청이 닫혀도 초대 자체라 보지 않는다.
   */
  @Query(
      value =
          """
          SELECT EXISTS (
            SELECT 1 FROM state.notice n
            JOIN state.response_request r ON r.id = n.response_request_id
            WHERE n.id = :noticeId AND n.kind IN ('REQUEST', 'RENOTIFY') AND r.status <> 'WAITING')
          """,
      nativeQuery = true)
  boolean isRequestClosed(@Param("noticeId") UUID noticeId);

  /**
   * 이 통지가 문자 모으기(03 1-4 "문자 모으기", 04 4-2, NOTI-1) 대상인가: 응답 요청에 걸린 요청·재통지 문자이고 링크를 담지 않으며(초대·가입 전
   * 상대의 기록마다 링크는 하나씩 보냄) 정산 끝내기가 아니다(03 6-6 7번 "정산 끝내기는 묶지 않고 언제나 자기 문자"). 받는 사람이 연결된 회원인지는 작업자가
   * 번호를 읽을 때 본다.
   */
  @Query(
      value =
          """
          SELECT EXISTS (
            SELECT 1 FROM state.notice n
            JOIN state.response_request r ON r.id = n.response_request_id
            WHERE n.id = :noticeId AND n.channel = 'SMS' AND n.link_id IS NULL
              AND n.kind IN ('REQUEST', 'RENOTIFY') AND r.kind <> 'SETTLE_FINISH')
          """,
      nativeQuery = true)
  boolean isCollectable(@Param("noticeId") UUID noticeId);

  /**
   * 모을 수 있는 다른 대기 줄을 잠가 가져온다: 같은 호실·같은 받는 자리이고, {@link #isCollectable}과 같은 조건의 발송 요청됨 통지이며, 요청이 아직
   * 기다림이고(닫힌 요청의 줄은 자기 차례에 보내기 전 취소로 끝남), 보낼 시각이 {@code dueBy} 이전인 줄(아직 때가 안 된 줄 포함. 다만 업체 실패로 다시
   * 시도를 기다리는 줄({@code attempts > 0})은 그 간격을 지키게 때가 된 것만). 줄과 통지를 함께 잠그되 {@code SKIP LOCKED}라 남이 잡은
   * 줄을 기다리지 않는다(이끄는 통지를 먼저 잠근 뒤 부름. 이미 잡은 줄 잠금은 트랜잭션 끝까지 남아 그 줄을 잠그려는 취소는 기다릴 수 있으나 교착은 아님). 다른
   * 작업자가 잡은 줄은 건너뛴다(그 줄은 그 작업자가 따로 보냄, 같은 통지를 두 번 보내지 않음). 트랜잭션 안에서만 부른다.
   */
  @Query(
      value =
          """
          SELECT o.id, o.kind, o.dedupe_key, o.payload, o.status, o.attempts, o.next_attempt_at,
            o.created_at, o.version
          FROM state.outbox o
          JOIN state.notice n ON o.dedupe_key = 'sms:' || n.id::text
          JOIN state.response_request r ON r.id = n.response_request_id
          WHERE o.status = 'PENDING' AND o.kind = 'SMS' AND o.next_attempt_at <= :dueBy
            AND (o.attempts = 0 OR o.next_attempt_at <= :now)
            AND n.room_record_id = :roomRecordId AND n.recipient_party_id = :recipientPartyId
            AND n.id <> :leadNoticeId AND n.status = 'REQUESTED' AND n.channel = 'SMS'
            AND n.link_id IS NULL AND n.kind IN ('REQUEST', 'RENOTIFY') AND r.kind <> 'SETTLE_FINISH'
            AND r.status = 'WAITING'
          ORDER BY o.next_attempt_at, o.id
          LIMIT :limit
          FOR UPDATE OF o, n SKIP LOCKED
          """,
      nativeQuery = true)
  List<Outbox> lockCollectable(
      @Param("roomRecordId") UUID roomRecordId,
      @Param("recipientPartyId") UUID recipientPartyId,
      @Param("leadNoticeId") UUID leadNoticeId,
      @Param("dueBy") Instant dueBy,
      @Param("now") Instant now,
      @Param("limit") int limit);

  /**
   * 가져간 지 오래된 {@code SENDING} 문자 줄 후보(OPS-1, 04 4-2). 잠그지 않는다: 잠금은 통지 → 아웃박스 순서여야 해서(번호 고치기 취소·작업자
   * 결과 저장과 같은 순서) 복구가 줄마다 통지를 먼저 잠근 뒤 {@link #lockById}로 다시 읽어 확인한다. {@code SENDING} 동안 {@code
   * next_attempt_at}은 가져간 시각이다({@link Outbox#markSending}).
   */
  @Query(
      value =
          """
          SELECT id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version
          FROM state.outbox
          WHERE status = 'SENDING' AND kind = 'SMS' AND next_attempt_at <= :takenBefore
          ORDER BY next_attempt_at
          LIMIT :limit
          """,
      nativeQuery = true)
  List<Outbox> findStaleSending(
      @Param("takenBefore") Instant takenBefore, @Param("limit") int limit);

  /** 줄 하나를 잠가 다시 읽는다(기다림). 통지를 먼저 잠근 뒤에만 부른다. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT o FROM Outbox o WHERE o.id = :id")
  Optional<Outbox> lockById(@Param("id") UUID id);

  /**
   * 중복 방지 키로 문자 줄을 잠근다(#100 U2 취소). {@code SKIP LOCKED}가 아니라 기다린다: 작업자가 가져가는 중이면 그 결과({@code
   * SENDING}이면 취소 안 함, 되돌아가면 {@code PENDING}이라 취소)를 보고 정해야 해서다. 상태로 거르지 않고, 여러 행은 ID 순서로 잠근다. 종류도
   * 함께 본다: 키 모양이 같아도 다른 종류의 작업(파일 삭제·감사 기록 등)은 문자 줄이 아니다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT o FROM Outbox o WHERE o.kind = :kind AND o.dedupeKey IN :dedupeKeys ORDER BY o.id")
  List<Outbox> lockByDedupeKeys(
      @Param("kind") OutboxKind kind, @Param("dedupeKeys") Collection<String> dedupeKeys);

  /**
   * 고아 파일 확인 줄을 남기거나, 같은 키의 줄이 남아 있으면 시각을 새로 정한다(05 불변식 17). {@code DO NOTHING}이 아니라 {@code DO
   * UPDATE}다: 그 줄을 확인 작업이 {@code FOR UPDATE}로 잡고 있으면 끝날 때까지 기다려야 하고(확인 작업이 곧 지울 파일을 다시 복사하지 않게),
   * 시각도 늦춰야 지난 시각의 줄이 방금 복사한 파일을 지우지 않는다.
   */
  @Modifying
  @Query(
      value =
          """
          INSERT INTO state.outbox AS o
            (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
          VALUES (:id, 'ORPHAN_CHECK', :dedupeKey, CAST(:payload AS jsonb), 'PENDING', 0,
            :nextAttemptAt, :createdAt, 0)
          ON CONFLICT (dedupe_key) DO UPDATE
            SET payload = EXCLUDED.payload, status = 'PENDING', attempts = 0,
                next_attempt_at = EXCLUDED.next_attempt_at, version = o.version + 1
            WHERE o.status <> 'SENDING'
          """,
      nativeQuery = true)
  int upsertOrphanCheck(
      @Param("id") UUID id,
      @Param("dedupeKey") String dedupeKey,
      @Param("payload") String payload,
      @Param("nextAttemptAt") Instant nextAttemptAt,
      @Param("createdAt") Instant createdAt);

  /**
   * 확인할 시각이 지난 고아 파일 확인 줄과, 가져간 시각이 {@code staleBefore} 이전인 지우는 중({@code SENDING}) 줄을 잠가
   * 가져온다(OPS-2, 04 5-1). {@code SKIP LOCKED}라서 확인 작업 둘이 같은 줄을 가져가지 않는다. 같은 사진의 재등록({@link
   * #upsertOrphanCheck}·{@link #deleteByKindAndDedupeKeys})은 잡힌 줄을 기다린다. 트랜잭션 안에서만 부른다.
   */
  @Query(
      value =
          """
          SELECT id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version
          FROM state.outbox
          WHERE kind = 'ORPHAN_CHECK'
            AND ((status = 'PENDING' AND next_attempt_at <= :now)
              OR (status = 'SENDING' AND next_attempt_at <= :staleBefore))
          ORDER BY next_attempt_at, id
          LIMIT :limit
          FOR UPDATE SKIP LOCKED
          """,
      nativeQuery = true)
  List<Outbox> lockDueOrphanChecks(
      @Param("now") Instant now,
      @Param("staleBefore") Instant staleBefore,
      @Param("limit") int limit);

  /**
   * 시각이 된 사진 파일 삭제 줄과, 가져간 시각이 {@code staleBefore} 이전인 지우는 중({@code SENDING}) 줄을 잠가 가져온다(06 PHO-5b,
   * {@code S3DeleteOutbox}). {@code SKIP LOCKED}라서 작업자 둘이 같은 줄을 가져가지 않는다. 트랜잭션 안에서만 부른다.
   */
  @Query(
      value =
          """
          SELECT id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version
          FROM state.outbox
          WHERE kind = 'S3_DELETE'
            AND ((status = 'PENDING' AND next_attempt_at <= :now)
              OR (status = 'SENDING' AND next_attempt_at <= :staleBefore))
          ORDER BY next_attempt_at, id
          LIMIT :limit
          FOR UPDATE SKIP LOCKED
          """,
      nativeQuery = true)
  List<Outbox> lockDueS3Deletes(
      @Param("now") Instant now,
      @Param("staleBefore") Instant staleBefore,
      @Param("limit") int limit);

  /** 보낼 시각이 지났는데 아직 꺼내지 않은 문자 줄 수(지표 {@code homestamp.sms.outbox.due}). */
  @Query(
      value =
          """
          SELECT count(*) FROM state.outbox
          WHERE status = 'PENDING' AND kind = 'SMS' AND next_attempt_at <= :now
          """,
      nativeQuery = true)
  long countDueSms(@Param("now") Instant now);

  /** 보낼 시각이 지난 대기 문자 줄 가운데 가장 이른 줄이 {@code now}까지 기다린 초(지표). 없으면 null. */
  @Query(
      value =
          """
          SELECT CAST(floor(EXTRACT(EPOCH FROM (CAST(:now AS timestamptz) - min(next_attempt_at))))
                 AS bigint)
          FROM state.outbox
          WHERE status = 'PENDING' AND kind = 'SMS' AND next_attempt_at <= :now
          """,
      nativeQuery = true)
  Long oldestDueSmsWaitSeconds(@Param("now") Instant now);

  /** 아직 끝나지 않은(대기·지우는 중) 사진 파일 삭제 줄 가운데 {@code createdBefore} 전에 생긴 수(지표). */
  @Query(
      value =
          """
          SELECT count(*) FROM state.outbox
          WHERE kind = 'S3_DELETE' AND status IN ('PENDING', 'SENDING') AND created_at < :createdBefore
          """,
      nativeQuery = true)
  long countOpenS3DeletesCreatedBefore(@Param("createdBefore") Instant createdBefore);

  /** 지울 키를 몰라 실패로 둔 사진 파일 삭제 줄 수(지표). */
  @Query(
      value = "SELECT count(*) FROM state.outbox WHERE kind = 'S3_DELETE' AND status = 'FAILED'",
      nativeQuery = true)
  long countFailedS3Deletes();

  /**
   * 시각이 된 삭제 기록 옮겨 쓰기 줄과, 가져간 시각이 {@code staleBefore} 이전인 쓰는 중({@code SENDING}) 줄을 잠가 가져온다(#775 8번,
   * {@code AuditWriteOutbox}). {@code SKIP LOCKED}라서 작업자 둘이 같은 줄을 가져가지 않는다. 트랜잭션 안에서만 부른다.
   */
  @Query(
      value =
          """
          SELECT id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version
          FROM state.outbox
          WHERE kind = 'AUDIT_WRITE'
            AND ((status = 'PENDING' AND next_attempt_at <= :now)
              OR (status = 'SENDING' AND next_attempt_at <= :staleBefore))
          ORDER BY next_attempt_at, id
          LIMIT :limit
          FOR UPDATE SKIP LOCKED
          """,
      nativeQuery = true)
  List<Outbox> lockDueAuditWrites(
      @Param("now") Instant now,
      @Param("staleBefore") Instant staleBefore,
      @Param("limit") int limit);

  /** 아직 끝나지 않은(대기·쓰는 중) 삭제 기록 옮겨 쓰기 줄 가운데 {@code createdBefore} 전에 생긴 수(지표). */
  @Query(
      value =
          """
          SELECT count(*) FROM state.outbox
          WHERE kind = 'AUDIT_WRITE' AND status IN ('PENDING', 'SENDING') AND created_at < :createdBefore
          """,
      nativeQuery = true)
  long countOpenAuditWritesCreatedBefore(@Param("createdBefore") Instant createdBefore);

  /** 같은 키의 파일이 이미 있어(412) 운영 확인을 기다리는 삭제 기록 옮겨 쓰기 줄 수(지표). */
  @Query(
      value = "SELECT count(*) FROM state.outbox WHERE kind = 'AUDIT_WRITE' AND status = 'FAILED'",
      nativeQuery = true)
  long countFailedAuditWrites();

  /** 아직 끝나지 않은 고아 파일 확인 줄 가운데 {@code createdBefore} 전에 생긴 수(지표, OPS-2 켜기 조건 #699). */
  @Query(
      value =
          """
          SELECT count(*) FROM state.outbox
          WHERE kind = 'ORPHAN_CHECK' AND status IN ('PENDING', 'SENDING') AND created_at < :createdBefore
          """,
      nativeQuery = true)
  long countOpenOrphanChecksCreatedBefore(@Param("createdBefore") Instant createdBefore);

  /** 지울 키를 몰라 실패로 둔 고아 파일 확인 줄 수(지표). */
  @Query(
      value = "SELECT count(*) FROM state.outbox WHERE kind = 'ORPHAN_CHECK' AND status = 'FAILED'",
      nativeQuery = true)
  long countFailedOrphanChecks();

  /** 고아 파일 확인 줄의 키와 상태. */
  interface OrphanCheckState {
    String getDedupeKey();

    String getStatus();
  }

  /**
   * 고아 파일 확인 줄을 잠가 키와 상태를 읽는다(카드 저장). 상태로 거르지 않고 기다린다: 확인 작업이 잡고 있으면 끝난 뒤의 상태({@code DONE})를 봐야 한다.
   * 엔터티가 아니라 값으로 읽어, 같은 트랜잭션에 남은 옛 엔터티 상태를 쓰지 않는다. 여러 행은 ID 순서로 잠근다.
   */
  @Query(
      value =
          """
          SELECT dedupe_key AS dedupeKey, status AS status FROM state.outbox
          WHERE kind = 'ORPHAN_CHECK' AND dedupe_key IN (:dedupeKeys)
          ORDER BY id
          FOR UPDATE
          """,
      nativeQuery = true)
  List<OrphanCheckState> lockOrphanChecks(@Param("dedupeKeys") Collection<String> dedupeKeys);

  /** 고아 파일 확인 줄을 지운다. 사진 카드를 저장하는 트랜잭션에서 부른다. */
  @Modifying
  @Query("DELETE FROM Outbox o WHERE o.kind = :kind AND o.dedupeKey IN :dedupeKeys")
  int deleteByKindAndDedupeKeys(
      @Param("kind") OutboxKind kind, @Param("dedupeKeys") Collection<String> dedupeKeys);
}
