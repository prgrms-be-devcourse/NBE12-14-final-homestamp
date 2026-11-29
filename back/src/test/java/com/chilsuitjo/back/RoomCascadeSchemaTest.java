package com.chilsuitjo.back;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

class RoomCascadeSchemaTest extends SchemaTestSupport {
  @Test
  void deletesOnlyOwnedGraphIncludingCircularVersionAndPhotoReferences() {
    UUID room = graph();
    UUID otherRoom = graph();
    jdbc.execute("SET LOCAL app.purge = 'on'");
    assertEquals(1, jdbc.update("DELETE FROM room_record WHERE id = ?", room));
    for (String table :
        jdbc.queryForList(
            """
            SELECT table_schema || '.' || table_name FROM information_schema.columns
            WHERE table_schema IN ('state', 'record', 'log') AND column_name = 'room_record_id'
            """,
            String.class)) {
      assertEquals(
          0L,
          jdbc.queryForObject(
              "SELECT count(*) FROM " + table + " WHERE room_record_id = ?", Long.class, room),
          table);
    }
    assertEquals(
        1L,
        jdbc.queryForObject(
            "SELECT count(*) FROM room_record WHERE id = ?", Long.class, otherRoom));
    assertEquals(
        1L,
        jdbc.queryForObject(
            "SELECT count(*) FROM repair_case WHERE room_record_id = ?", Long.class, otherRoom));
  }

  @Test
  void noticeEvidenceCannotBeDeletedWhileItsNotificationRemainsButNotificationCan() {
    UUID room = room();
    UUID request = request(room, "END_REQUEST", null, "WAITING", "TENANT");
    UUID notice = responseNotification(room, request);
    jdbc.execute("SAVEPOINT before_notice_delete");
    assertThrows(
        DataAccessException.class, () -> jdbc.update("DELETE FROM notice WHERE id = ?", notice));
    jdbc.execute("ROLLBACK TO SAVEPOINT before_notice_delete");
    // 알림함 정리·탈퇴는 알림만 지운다. 통지는 받는 자리별 증거로 남는다
    assertEquals(1, jdbc.update("DELETE FROM in_app_notification WHERE notice_id = ?", notice));
    assertEquals(
        1L, jdbc.queryForObject("SELECT count(*) FROM notice WHERE id = ?", Long.class, notice));
  }

  @Test
  void ordinaryDeleteStillCannotEraseAppendOnlyChildren() {
    UUID room = graph();
    assertThrows(
        DataAccessException.class, () -> jdbc.update("DELETE FROM room_record WHERE id = ?", room));
  }

  @Test
  void roomMergeReferenceCannotCascadeIntoAnotherRoom() {
    UUID target = graph();
    UUID source = room();
    jdbc.update(
        "UPDATE room_record SET joined_into_id = ?, joined_at = CURRENT_TIMESTAMP WHERE id = ?",
        target,
        source);
    jdbc.execute("SET LOCAL app.purge = 'on'");
    assertThrows(
        DataAccessException.class,
        () -> jdbc.update("DELETE FROM room_record WHERE id = ?", target));
  }

  private UUID graph() {
    UUID room = room();
    UUID repair = repair(room);
    UUID request = request(room, "DEFECT_CONFIRM", repair, "WAITING", "TENANT");
    UUID photo = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO photo (id, room_record_id, repair_case_id, stage, uploaded_by_side,
          original_key, thumb_key, original_sha256, thumb_sha256, size_bytes, created_at)
        VALUES (?, ?, ?, 'BEFORE', 'TENANT', ?, ?, ?, ?, 1, CURRENT_TIMESTAMP)
        """,
        photo,
        room,
        repair,
        photo.toString(),
        photo + "-thumb",
        "a".repeat(64),
        "b".repeat(64));
    jdbc.update(
        """
        INSERT INTO photo_visibility (photo_id, room_record_id, created_at, version)
        VALUES (?, ?, CURRENT_TIMESTAMP, 0)
        """,
        photo,
        room);
    jdbc.update(
        """
        INSERT INTO action (id, room_record_id, room_seq, prev_hash, hash, actor_key,
          type, idempotency_key, response_request_id, request_id, hash_version, created_at)
        VALUES (?, ?, 1, ?, ?, 'server', 'REGISTER', ?, ?, gen_random_uuid(), 1, CURRENT_TIMESTAMP)
        """,
        UUID.randomUUID(),
        room,
        new byte[32],
        new byte[32],
        room.toString(),
        request);
    responseNotification(room, request);
    return room;
  }

  /**
   * 응답 필요 알림과 그 통지(V18 {@code notice_id}, ON DELETE 없음). 보관 삭제는 호실 한 문장에서 두 행을 각자 호실 CASCADE로 지우므로
   * 통지 외래 키가 막지 않아야 한다.
   */
  private UUID responseNotification(UUID room, UUID request) {
    UUID member = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, created_at, version) VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        member);
    UUID party = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, 'LANDLORD', ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        party,
        room,
        member);
    UUID notice = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO notice (id, room_record_id, response_request_id, recipient_party_id, kind,
          channel, status, created_at, version)
        VALUES (?, ?, ?, ?, 'REQUEST', 'IN_APP', 'REQUESTED', CURRENT_TIMESTAMP, 0)
        """,
        notice,
        room,
        request,
        party);
    jdbc.update(
        """
        INSERT INTO in_app_notification (id, member_id, room_record_id, kind, response_request_id,
          notice_id, created_at, expires_at, version)
        VALUES (?, ?, ?, 'RESPONSE', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '30 days', 0)
        """,
        UUID.randomUUID(),
        member,
        room,
        request,
        notice);
    return notice;
  }
}
