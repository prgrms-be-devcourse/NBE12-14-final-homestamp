package com.chilsuitjo.back;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chilsuitjo.back.room.service.WithdrawalRoomPurge;
import com.chilsuitjo.back.room.service.WithdrawalRoomPurge.Outcome;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/** 탈퇴로 통째 지울 호실(#775 2번, {@link WithdrawalRoomPurge}, V37 {@code state.purge_withdrawn_room}). */
class WithdrawalRoomPurgeSchemaTest extends SchemaTestSupport {

  @Test
  void deletesSoloRoomOfWithdrawnMemberWithAuditAndFileJobs() {
    UUID room = room();
    party(room, "TENANT", "WITHDRAWN");
    party(room, "LANDLORD", "INVITED");
    UUID repair = repair(room);
    UUID first = action(room, 1, "repair_case_id", repair);
    UUID photo = photo(room, repair);
    UUID second = action(room, 2, "photo_id", photo);
    Map<String, Object> original =
        jdbc.queryForMap("SELECT prev_hash, hash FROM action WHERE id = ?", second);

    assertEquals(Outcome.DELETED, purgeAsWorker(room));

    assertEquals(0L, count("SELECT count(*) FROM room_record WHERE id = ?", room));
    assertEquals(0L, count("SELECT count(*) FROM action WHERE room_record_id = ?", room));
    assertEquals(0L, count("SELECT count(*) FROM photo WHERE room_record_id = ?", room));
    Map<String, Object> audit =
        jdbc.queryForMap(
            "SELECT room_seq, prev_hash, action_hash, chain_room_id, reason FROM deletion_log"
                + " WHERE target_kind = 'ACTION' AND target_id = ?",
            second);
    assertEquals(2L, ((Number) audit.get("room_seq")).longValue());
    assertArrayEquals((byte[]) original.get("prev_hash"), (byte[]) audit.get("prev_hash"));
    assertArrayEquals((byte[]) original.get("hash"), (byte[]) audit.get("action_hash"));
    assertEquals(room, audit.get("chain_room_id"));
    assertEquals("WITHDRAWAL", audit.get("reason"));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_kind = 'ACTION' AND target_id = ?",
            first));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_kind = 'PHOTO' AND target_id = ?",
            photo));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_kind = 'ROOM_RECORD' AND target_id = ?",
            room));
    assertEquals(
        4L,
        count(
            "SELECT count(*) FROM outbox o JOIN deletion_log d ON o.dedupe_key = 'audit:' || d.id"
                + " WHERE o.kind = 'AUDIT_WRITE' AND d.target_id IN (?, ?, ?, ?)",
            first,
            second,
            photo,
            room));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key = ?"
                + " AND payload->>'thumbKey' = ?",
            "s3-delete:photos/" + photo + "/original.jpg",
            "photos/" + photo + "/thumb.jpg"));
    assertEquals(Outcome.NOT_FOUND, purgeAsWorker(room));
  }

  @Test
  void deletesRoomWhereBothSidesWithdrew() {
    UUID room = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    party(room, "TENANT", "WITHDRAWN");
    party(room, "LANDLORD", "WITHDRAWN");
    action(room, 1, "repair_case_id", repair(room));

    assertEquals(Outcome.DELETED, purgeAsWorker(room));
    assertEquals(0L, count("SELECT count(*) FROM room_record WHERE id = ?", room));
  }

  @Test
  void keepsRoomWithConnectedOrSharingStoppedSeat() {
    UUID connected = room();
    party(connected, "TENANT", "WITHDRAWN");
    party(connected, "LANDLORD", "CONNECTED");
    UUID stopped = room();
    party(stopped, "TENANT", "WITHDRAWN");
    party(stopped, "LANDLORD", "SHARING_STOPPED");

    assertEquals(Outcome.KEPT_OCCUPIED, purgeAsWorker(connected));
    assertEquals(Outcome.KEPT_OCCUPIED, purgeAsWorker(stopped));
    assertEquals(1L, count("SELECT count(*) FROM room_record WHERE id = ?", connected));
  }

  @Test
  void keepsRoomWithoutWithdrawnSeat() {
    UUID room = room();
    party(room, "TENANT", "EMPTY");

    assertEquals(Outcome.KEPT_NOT_WITHDRAWN, purgeAsWorker(room));
    assertEquals(0L, count("SELECT count(*) FROM deletion_log WHERE target_id = ?", room));
  }

  @Test
  void keepsRoomThatAnotherRoomJoinedInto() {
    UUID room = room();
    party(room, "TENANT", "WITHDRAWN");
    UUID before = room();
    jdbc.update(
        "UPDATE room_record SET joined_into_id = ?, joined_at = CURRENT_TIMESTAMP WHERE id = ?",
        room,
        before);

    assertEquals(Outcome.KEPT_JOINED, purgeAsWorker(room));
  }

  /**
   * 호실 FK가 {@code ON DELETE CASCADE}인 표는 호실과 함께 지워진다(#775 D 7311581055 2번): 자리(초대 번호 포함)·링크·통지·확인
   * 요청·호실 알림. 아웃박스는 호실 FK가 없어 줄이 남지만 payload는 통지 ID뿐이다(작업자가 통지 없음으로 끝냄).
   */
  @Test
  void deletesSeatsLinksNoticesRequestsAndRoomNotificationsButKeepsOutboxRows() {
    UUID room = room();
    party(room, "TENANT", "WITHDRAWN");
    party(room, "LANDLORD", "INVITED");
    jdbc.update(
        "UPDATE party SET invite_phone = '01055556666' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    UUID invited =
        jdbc.queryForObject(
            "SELECT id FROM party WHERE room_record_id = ? AND side = 'LANDLORD'",
            UUID.class,
            room);
    UUID member = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, email, status, created_at, version)"
            + " VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        member,
        member + "@test.local");
    jdbc.update(
        "INSERT INTO link (id, room_record_id, kind, party_id, token_hash, issued_by_member_id,"
            + " created_at, version) VALUES (?, ?, 'INVITE', ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        invited,
        UUID.randomUUID().toString(),
        member);
    UUID notice = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO notice (id, room_record_id, recipient_party_id, kind, channel, status,"
            + " created_at, version) VALUES (?, ?, ?, 'INVITE', 'SMS', 'REQUESTED', CURRENT_TIMESTAMP, 0)",
        notice,
        room,
        invited);
    jdbc.update(
        "INSERT INTO outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (gen_random_uuid(), 'SMS', ?, ?::jsonb, 'DONE', 0,"
            + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
        "sms:" + notice,
        "{\"noticeId\":\"" + notice + "\"}");
    request(room, "DEFECT_CONFIRM", repair(room), "WAITING", "TENANT");
    jdbc.update(
        "INSERT INTO in_app_notification (id, room_record_id, member_id, kind, topic, expires_at,"
            + " created_at, version) VALUES (gen_random_uuid(), ?, ?, 'INFO', 'REPAIR_PHOTO_ADDED',"
            + " CURRENT_TIMESTAMP + interval '30 days', CURRENT_TIMESTAMP, 0)",
        room,
        member);

    assertEquals(Outcome.DELETED, purgeAsWorker(room));

    for (String table :
        new String[] {"party", "link", "notice", "response_request", "in_app_notification"}) {
      assertEquals(
          0L, count("SELECT count(*) FROM " + table + " WHERE room_record_id = ?", room), table);
    }
    assertEquals(
        0L,
        count(
            "SELECT count(*) FROM party WHERE invite_phone = '01055556666'" + " AND id = ?",
            invited));
    assertEquals(
        "{\"noticeId\": \"" + notice + "\"}",
        jdbc.queryForObject(
            "SELECT payload::text FROM outbox WHERE dedupe_key = ?",
            String.class,
            "sms:" + notice));
  }

  @Test
  void roleWithoutGrantCannotRunAndTimestampIsRequired() {
    UUID room = room();
    party(room, "TENANT", "WITHDRAWN");
    jdbc.execute("SAVEPOINT before_null_time");
    var nullTime =
        assertThrows(
            DataAccessException.class,
            () ->
                jdbc.queryForObject(
                    "SELECT state.purge_withdrawn_room(?, NULL)", String.class, room));
    assertTrue(nullTime.getMessage().contains("audit timestamp is required"), nullTime::getMessage);
    jdbc.execute("ROLLBACK TO SAVEPOINT before_null_time");
    String app = role();
    jdbc.execute("SET LOCAL ROLE " + app);

    var error =
        assertThrows(
            DataAccessException.class,
            () -> new WithdrawalRoomPurge(jdbc).purge(room, Instant.now()));
    assertTrue(
        error
            .getMostSpecificCause()
            .getMessage()
            .contains("permission denied for function purge_withdrawn_room"),
        error.getMostSpecificCause()::getMessage);
  }

  /** 스키마 USAGE와 이 함수 EXECUTE만 가진 역할(표 권한 없음). {@code FOR UPDATE}·감사·아웃박스·호실 삭제를 모두 함수가 한다. */
  private Outcome purgeAsWorker(UUID room) {
    String worker = role();
    jdbc.execute(
        "GRANT EXECUTE ON FUNCTION state.purge_withdrawn_room(uuid, timestamptz) TO " + worker);
    jdbc.execute("SET LOCAL ROLE " + worker);
    // 실패하면 트랜잭션이 깨져 RESET ROLE도 실패해 원인을 가리므로 finally에 두지 않는다(롤백이 역할도 되돌림)
    Outcome outcome = new WithdrawalRoomPurge(jdbc).purge(room, Instant.now());
    jdbc.execute("RESET ROLE");
    return outcome;
  }

  private String role() {
    String role = "test_purge_" + UUID.randomUUID().toString().replace("-", "");
    jdbc.execute("CREATE ROLE " + role + " NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE");
    jdbc.execute("GRANT USAGE ON SCHEMA state, record, log TO " + role);
    return role;
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private void party(UUID room, String side, String status) {
    UUID member = null;
    if (status.equals("CONNECTED") || status.equals("SHARING_STOPPED")) {
      member = UUID.randomUUID();
      jdbc.update(
          "INSERT INTO member (id, email, status, created_at, version)"
              + " VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
          member,
          member + "@test.local");
    }
    jdbc.update(
        "INSERT INTO party (id, room_record_id, side, member_id, status, sharing_stopped_at,"
            + " created_at, version) VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side,
        member,
        status,
        status.equals("SHARING_STOPPED") ? java.sql.Timestamp.from(Instant.now()) : null);
  }

  private UUID action(UUID room, long seq, String column, UUID target) {
    UUID id = UUID.randomUUID();
    byte[] prev = new byte[32];
    byte[] hash = new byte[32];
    prev[0] = (byte) (seq - 1);
    hash[0] = (byte) seq;
    jdbc.update(
        "INSERT INTO action (id, room_record_id, room_seq, prev_hash, hash, actor_side, actor_key,"
            + " type, idempotency_key, request_id, hash_version, created_at, "
            + column
            + ") VALUES (?, ?, ?, ?, ?, 'TENANT', 'test', 'REGISTER', ?, gen_random_uuid(), 1,"
            + " CURRENT_TIMESTAMP, ?)",
        id,
        room,
        seq,
        prev,
        hash,
        id.toString(),
        target);
    return id;
  }

  private UUID photo(UUID room, UUID repair) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO photo (id, room_record_id, repair_case_id, stage, uploaded_by_side,"
            + " original_key, thumb_key, original_sha256, thumb_sha256, size_bytes, created_at)"
            + " VALUES (?, ?, ?, 'BEFORE', 'TENANT', ?, ?, ?, ?, 1, CURRENT_TIMESTAMP)",
        id,
        room,
        repair,
        "photos/" + id + "/original.jpg",
        "photos/" + id + "/thumb.jpg",
        "0".repeat(64),
        "0".repeat(64));
    return id;
  }
}
