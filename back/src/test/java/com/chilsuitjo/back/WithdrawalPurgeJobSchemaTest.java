package com.chilsuitjo.back;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.chilsuitjo.back.room.service.WithdrawalPurgeJob;
import com.chilsuitjo.back.room.service.WithdrawalPurgeJob.Summary;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 탈퇴 삭제 작업 한 번 실행(#775 1·2번, {@link WithdrawalPurgeJob}, V38 목록). 운영 Purge 역할처럼 스키마 USAGE·V37 함수
 * EXECUTE·목록 SELECT와 상태 칸 UPDATE만 가진 역할로 돌린다. 줄마다 트랜잭션은 세이브포인트로 흉내 낸다(시험 트랜잭션 안).
 */
class WithdrawalPurgeJobSchemaTest extends SchemaTestSupport {

  /** 2026-03-10 12:00 KST. */
  private static final Instant NOW = Instant.parse("2026-03-10T03:00:00Z");

  private String worker;

  @BeforeEach
  void worker() {
    worker = "test_purge_" + UUID.randomUUID().toString().replace("-", "");
    jdbc.execute("CREATE ROLE " + worker + " NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE");
    jdbc.execute("GRANT USAGE ON SCHEMA state, record, log TO " + worker);
    jdbc.execute(
        "GRANT EXECUTE ON FUNCTION state.purge_withdrawn_room(uuid, timestamptz),"
            + " state.purge_withdrawal_draft(uuid, text, uuid, timestamptz),"
            + " state.purge_withdrawal_stopped(uuid, uuid, timestamptz) TO "
            + worker);
    jdbc.execute("GRANT SELECT ON state.withdrawal_purge_target TO " + worker);
    jdbc.execute(
        "GRANT UPDATE (status, outcome, done_at) ON state.withdrawal_purge_target TO " + worker);
    // 커밋하는 다른 시험(탈퇴 흐름)이 남긴 목록은 이 시험 트랜잭션에서만 끝난 것으로 가린다(끝나면 되돌아감)
    jdbc.update(
        "UPDATE withdrawal_purge_target SET status = 'DONE', outcome = 'HIDDEN', done_at = now()"
            + " WHERE status = 'PENDING'");
    jdbc.execute("SET LOCAL app.purge = 'off'");
  }

  @Test
  void deletesSoloRoomAndEveryListedDraftOfTheSameKind() {
    UUID member = UUID.randomUUID();
    UUID solo = room();
    party(solo, "TENANT", "WITHDRAWN");
    UUID soloTarget = target(member, solo, "ROOM_RECORD", solo, NOW.minusSeconds(3600));
    UUID shared = connectedRoom();
    UUID first = repair(shared);
    UUID second = repair(shared);
    target(member, shared, "REPAIR_CASE", first, NOW.minusSeconds(3600));
    target(member, shared, "REPAIR_CASE", second, NOW.minusSeconds(3600));

    // 쪽 크기 1이라 쪽을 여러 번 넘는다
    Summary summary = runAsWorker(1);

    assertEquals(
        "purge-withdrawals deleted=3 not_found=0 kept_shown=0 kept_referenced=0 kept_occupied=0"
            + " kept_not_withdrawn=0 kept_joined=0 failed=0 remaining=0 due_soon=0 overdue=0",
        summary.line());
    assertEquals(0L, count("SELECT count(*) FROM room_record WHERE id = ?", solo));
    assertEquals(0L, count("SELECT count(*) FROM repair_case WHERE id IN (?, ?)", first, second));
    assertEquals(
        "DELETED",
        jdbc.queryForObject(
            "SELECT outcome FROM withdrawal_purge_target WHERE id = ? AND status = 'DONE'"
                + " AND done_at IS NOT NULL",
            String.class,
            soloTarget));
    // 다시 돌려도 할 일이 없다
    assertEquals(
        "purge-withdrawals deleted=0 not_found=0 kept_shown=0 kept_referenced=0 kept_occupied=0"
            + " kept_not_withdrawn=0 kept_joined=0 failed=0 remaining=0 due_soon=0 overdue=0",
        runAsWorker(100).line());
  }

  @Test
  void sameTargetIsListedOnceButSeveralDraftsAreNot() {
    UUID member = UUID.randomUUID();
    UUID shared = connectedRoom();
    UUID first = repair(shared);
    UUID second = repair(shared);

    target(member, shared, "REPAIR_CASE", first, NOW);
    target(member, shared, "REPAIR_CASE", first, NOW); // 탈퇴 다시 시도
    target(member, shared, "REPAIR_CASE", second, NOW);

    assertEquals(
        2L, count("SELECT count(*) FROM withdrawal_purge_target WHERE room_record_id = ?", shared));
  }

  @Test
  void refusedTargetStaysPendingAndOthersStillRun() {
    UUID member = UUID.randomUUID();
    UUID notWithdrawn = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        notWithdrawn);
    party(notWithdrawn, "TENANT", "EMPTY");
    UUID refused = target(member, notWithdrawn, "REPAIR_CASE", repair(notWithdrawn), NOW);
    UUID solo = room();
    party(solo, "TENANT", "WITHDRAWN");
    target(member, solo, "ROOM_RECORD", solo, NOW);

    Summary summary = runAsWorker(100);

    assertEquals(1, summary.count("DELETED"));
    assertEquals(1, summary.failed());
    assertEquals(1, summary.remaining());
    assertEquals(0, summary.overdue());
    assertEquals(
        "PENDING",
        jdbc.queryForObject(
            "SELECT status FROM withdrawal_purge_target WHERE id = ?", String.class, refused));
    assertEquals(0L, count("SELECT count(*) FROM room_record WHERE id = ?", solo));
  }

  /** ② 대상(행동 하나, V43): 탈퇴자 자기 공유 중단 뒤에 보인 수리 건에 남긴 사진 추가를 지운다(#775 4번). */
  @Test
  void deletesActionLeftAfterOwnStop() {
    UUID member = UUID.randomUUID();
    UUID shared = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        shared);
    jdbc.update(
        "INSERT INTO party (id, room_record_id, side, status, sharing_stopped_at, created_at,"
            + " version) VALUES (gen_random_uuid(), ?, 'TENANT', 'WITHDRAWN',"
            + " CURRENT_TIMESTAMP - interval '1 hour', CURRENT_TIMESTAMP, 0)",
        shared);
    party(shared, "LANDLORD", "CONNECTED");
    UUID shown = repair(shared);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    UUID action = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO action (id, room_record_id, room_seq, prev_hash, hash, actor_side, actor_key,"
            + " type, idempotency_key, request_id, hash_version, created_at, repair_case_id)"
            + " VALUES (?, ?, 1, ?, ?, 'TENANT', 'test', 'ADD_PHOTO', ?, gen_random_uuid(), 1,"
            + " CURRENT_TIMESTAMP, ?)",
        action,
        shared,
        new byte[32],
        new byte[32],
        action.toString(),
        shown);
    UUID target = target(member, shared, "ACTION", action, NOW);

    Summary summary = runAsWorker(100);

    assertEquals(1, summary.count("DELETED"));
    assertEquals(0L, count("SELECT count(*) FROM action WHERE id = ?", action));
    assertEquals(
        "DELETED",
        jdbc.queryForObject(
            "SELECT outcome FROM withdrawal_purge_target WHERE id = ?", String.class, target));
  }

  @Test
  void keptOutcomeIsDoneAndCounted() {
    UUID member = UUID.randomUUID();
    UUID occupied = room();
    party(occupied, "TENANT", "WITHDRAWN");
    party(occupied, "LANDLORD", "CONNECTED");
    UUID kept = target(member, occupied, "ROOM_RECORD", occupied, NOW);

    assertEquals(1, runAsWorker(100).count("KEPT_OCCUPIED"));
    assertEquals(
        "KEPT_OCCUPIED",
        jdbc.queryForObject(
            "SELECT outcome FROM withdrawal_purge_target WHERE id = ?", String.class, kept));
  }

  /**
   * KEEP-4j로 남긴 초안은 DONE이 되어 다음 실행이 다시 부르지 않는다(무한 재시도 없음). 판별 실패 기록(WITHDRAWAL_KEPT)도 한 줄뿐이다. 다시 도는
   * 것은 함수가 거절(예외)한 줄뿐이다({@link #refusedTargetStaysPendingAndOthersStillRun}).
   */
  @Test
  void keptDraftIsNotRetriedOnTheNextRun() {
    UUID member = UUID.randomUUID();
    UUID shared = connectedRoom();
    UUID draft = repair(shared);
    UUID shown = repair(shared);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    jdbc.update(
        "INSERT INTO supplement (id, room_record_id, repair_case_id, side, description, created_at)"
            + " VALUES (?, ?, ?, 'LANDLORD', '더', CURRENT_TIMESTAMP)",
        UUID.randomUUID(),
        shared,
        draft);
    UUID referenced = target(member, shared, "REPAIR_CASE", draft, NOW);
    UUID wasShown = target(member, shared, "REPAIR_CASE", shown, NOW);

    Summary first = runAsWorker(100);
    assertEquals(1, first.count("KEPT_REFERENCED"));
    assertEquals(1, first.count("KEPT_SHOWN"));
    assertEquals(0, first.count("DELETED"));
    assertEquals(
        "purge-withdrawals deleted=0 not_found=0 kept_shown=0 kept_referenced=0 kept_occupied=0"
            + " kept_not_withdrawn=0 kept_joined=0 failed=0 remaining=0 due_soon=0 overdue=0",
        runAsWorker(100).line());

    assertEquals(
        "DONE KEPT_REFERENCED",
        jdbc.queryForObject(
            "SELECT status || ' ' || outcome FROM withdrawal_purge_target WHERE id = ?",
            String.class,
            referenced));
    assertEquals(
        "DONE KEPT_SHOWN",
        jdbc.queryForObject(
            "SELECT status || ' ' || outcome FROM withdrawal_purge_target WHERE id = ?",
            String.class,
            wasShown));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_id = ? AND reason = 'WITHDRAWAL_KEPT'",
            draft));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", draft));
  }

  /** 기한: 탈퇴 KST 날짜 + 5일 그날 끝까지. 넘긴 것도 지우고 세며, 남은 것은 임박·초과로 센다. */
  @Test
  void countsOverdueEvenWhenProcessedAndDueSoonForLeftovers() {
    UUID member = UUID.randomUUID();
    UUID late = room();
    party(late, "TENANT", "WITHDRAWN");
    // 3월 4일 23:59 KST 탈퇴 → 3월 9일 끝까지. 지금(3월 10일)은 넘겼다
    target(member, late, "ROOM_RECORD", late, Instant.parse("2026-03-04T14:59:00Z"));
    UUID refusedRoom = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        refusedRoom);
    party(refusedRoom, "TENANT", "EMPTY");
    // 3월 5일 00:00 KST 탈퇴 → 3월 10일 끝까지. 오늘이 마지막 날이라 임박
    target(
        member,
        refusedRoom,
        "REPAIR_CASE",
        repair(refusedRoom),
        Instant.parse("2026-03-04T15:00:00Z"));

    Summary summary = runAsWorker(100);
    assertEquals(1, summary.count("DELETED"));
    assertEquals(1, summary.failed());
    assertEquals(1, summary.remaining());
    assertEquals(1, summary.dueSoon());
    assertEquals(1, summary.overdue());
  }

  @Test
  void roleWithoutGrantStopsTheRun() {
    UUID solo = room();
    party(solo, "TENANT", "WITHDRAWN");
    target(UUID.randomUUID(), solo, "ROOM_RECORD", solo, NOW);
    jdbc.execute(
        "REVOKE EXECUTE ON FUNCTION state.purge_withdrawn_room(uuid, timestamptz) FROM " + worker);
    jdbc.execute("SET LOCAL ROLE " + worker);

    assertThrows(DataAccessException.class, () -> job(100).run());
  }

  private Summary runAsWorker(int pageSize) {
    jdbc.execute("SET LOCAL ROLE " + worker);
    // 실패하면 트랜잭션이 깨져 RESET ROLE도 실패해 원인을 가리므로 finally에 두지 않는다
    Summary summary = job(pageSize).run();
    jdbc.execute("RESET ROLE");
    return summary;
  }

  private WithdrawalPurgeJob job(int pageSize) {
    return new WithdrawalPurgeJob(jdbc, savepoints(), Clock.fixed(NOW, ZoneOffset.UTC), pageSize);
  }

  /** 줄마다 트랜잭션 대신 세이브포인트. 실패하면 그 줄만 되돌린다. */
  private TransactionOperations savepoints() {
    return new TransactionOperations() {
      @Override
      public <T> T execute(TransactionCallback<T> action) {
        jdbc.execute("SAVEPOINT purge_target");
        try {
          T result = action.doInTransaction((TransactionStatus) null);
          jdbc.execute("RELEASE SAVEPOINT purge_target");
          return result;
        } catch (RuntimeException e) {
          jdbc.execute("ROLLBACK TO SAVEPOINT purge_target");
          throw e;
        }
      }
    };
  }

  private UUID target(UUID member, UUID room, String kind, UUID targetId, Instant withdrawnAt) {
    jdbc.update(
        "INSERT INTO withdrawal_purge_target (id, member_id, room_record_id, target_kind, target_id,"
            + " withdrawn_at, created_at) VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, ?)"
            + " ON CONFLICT DO NOTHING",
        member,
        room,
        kind,
        targetId,
        Timestamp.from(withdrawnAt),
        Timestamp.from(withdrawnAt));
    return jdbc.queryForObject(
        "SELECT id FROM withdrawal_purge_target WHERE member_id = ? AND room_record_id = ?"
            + " AND target_kind = ? AND target_id = ?",
        UUID.class,
        member,
        room,
        kind,
        targetId);
  }

  /** 상대가 연결된 적 있는 호실. 세입자(초안을 만든 측)는 탈퇴함, 집주인은 연결됨. */
  private UUID connectedRoom() {
    UUID room = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    party(room, "TENANT", "WITHDRAWN");
    party(room, "LANDLORD", "CONNECTED");
    return room;
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private void party(UUID room, String side, String status) {
    UUID member = null;
    if (status.equals("CONNECTED")) {
      member = UUID.randomUUID();
      jdbc.update(
          "INSERT INTO member (id, email, status, created_at, version)"
              + " VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
          member,
          member + "@test.local");
    }
    jdbc.update(
        "INSERT INTO party (id, room_record_id, side, member_id, status, created_at, version)"
            + " VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side,
        member,
        status);
  }
}
