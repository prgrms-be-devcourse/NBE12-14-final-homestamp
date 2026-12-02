package com.chilsuitjo.back;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/**
 * 탈퇴 부분 삭제 ②(#775 4번, V43 {@code state.purge_withdrawal_stopped}). 탈퇴자 측이 자기 공유 중단 뒤에 남긴 행동 하나와 그
 * 행동이 만든 진행 상황·사진을 지운다. 단위와 남김 조건은 #314 판단 규칙 {@code WithdrawalUnseen.partialItems()}와 같다.
 */
class WithdrawalStoppedPurgeSchemaTest extends SchemaTestSupport {

  /** 세입자(탈퇴자)가 공유를 그만둔 시각. */
  private static final Instant STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  private final AtomicLong seq = new AtomicLong();
  private UUID room;
  private UUID shownCase;

  @BeforeEach
  void connectedRoomWhereTenantStoppedThenWithdrew() {
    jdbc.execute("SET LOCAL app.purge = 'off'");
    room = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    party("TENANT", null, "WITHDRAWN", STOPPED);
    UUID landlord = member();
    party("LANDLORD", landlord, "CONNECTED", null);
    shownCase = repair(room);
    jdbc.update(
        "UPDATE repair_case SET first_shown_at = ? WHERE id = ?",
        Timestamp.from(STOPPED.minusSeconds(3600)),
        shownCase);
  }

  @Test
  void deletesProgressNoteWithItsPhotoAndLeavesAuditFileJobAndChainHead() {
    Instant at = STOPPED.plusSeconds(60);
    UUID note = progressNote(at);
    UUID photo = photo("progress_note_id", note);
    UUID action = action("NOTE_PROGRESS", "TENANT", at, shownCase, photo);
    chainHead();
    Map<String, Object> before =
        jdbc.queryForMap(
            "SELECT last_seq, last_hash FROM action_chain_head WHERE room_record_id = ?", room);
    Map<String, Object> original =
        jdbc.queryForMap("SELECT room_seq, prev_hash, hash FROM action WHERE id = ?", action);

    assertEquals("DELETED", purge(action));

    assertEquals(0L, count("SELECT count(*) FROM action WHERE id = ?", action));
    assertEquals(0L, count("SELECT count(*) FROM progress_note WHERE id = ?", note));
    assertEquals(0L, count("SELECT count(*) FROM photo WHERE id = ?", photo));
    Map<String, Object> audit =
        jdbc.queryForMap(
            "SELECT room_seq, prev_hash, action_hash, chain_room_id, reason FROM deletion_log"
                + " WHERE target_kind = 'ACTION' AND target_id = ?",
            action);
    assertEquals(original.get("room_seq"), audit.get("room_seq"));
    assertArrayEquals((byte[]) original.get("prev_hash"), (byte[]) audit.get("prev_hash"));
    assertArrayEquals((byte[]) original.get("hash"), (byte[]) audit.get("action_hash"));
    assertEquals(room, audit.get("chain_room_id"));
    assertEquals("WITHDRAWAL", audit.get("reason"));
    assertEquals(1L, audited("PROGRESS_NOTE", note, "WITHDRAWAL"));
    assertEquals(1L, audited("PHOTO", photo, "WITHDRAWAL"));
    assertEquals(
        3L,
        count(
            "SELECT count(*) FROM outbox o JOIN deletion_log d ON o.dedupe_key = 'audit:' || d.id"
                + " WHERE o.kind = 'AUDIT_WRITE' AND d.target_id IN (?, ?, ?)",
            action,
            note,
            photo));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key = ?",
            "s3-delete:" + originalKey(photo)));
    // 체인 머리는 그대로(다음 행동이 지운 번호를 다시 쓰지 않음, V9)
    Map<String, Object> after =
        jdbc.queryForMap(
            "SELECT last_seq, last_hash FROM action_chain_head WHERE room_record_id = ?", room);
    assertEquals(before.get("last_seq"), after.get("last_seq"));
    assertArrayEquals((byte[]) before.get("last_hash"), (byte[]) after.get("last_hash"));
    assertEquals("NOT_FOUND", purge(action));
  }

  @Test
  void deletesAddedPhotosOnShownCase() {
    UUID first = photo("repair_case_id", shownCase);
    UUID second = photo("repair_case_id", shownCase);
    UUID action = action("ADD_PHOTO", "TENANT", STOPPED.plusSeconds(1), shownCase, first, second);

    assertEquals("DELETED", purge(action));

    assertEquals(0L, count("SELECT count(*) FROM photo WHERE id IN (?, ?)", first, second));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", shownCase));
    assertEquals(
        2L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key IN (?, ?)",
            "s3-delete:" + originalKey(first),
            "s3-delete:" + originalKey(second)));
  }

  /** 03 6-4 "나만 보는 기록 전부": 거주 확인은 행동만 지운다(B 7330965917 동의: 상태 행에 남는 값이 없음). */
  @Test
  void deletesConfirmLivingActionOnly() {
    UUID action = action("CONFIRM_LIVING", "TENANT", STOPPED.plusSeconds(5), null);

    assertEquals("DELETED", purge(action));

    assertEquals(0L, count("SELECT count(*) FROM action WHERE id = ?", action));
    assertEquals(1L, count("SELECT count(*) FROM deletion_log WHERE target_id = ?", action));
  }

  /** 그만두기 전(같은 시각 포함)에 남긴 행동은 상대에게 보였으므로 남긴다(#314 규칙 isAfter와 같음). */
  @Test
  void keepsActionLeftBeforeOrAtTheStop() {
    UUID before =
        action(
            "ADD_PHOTO",
            "TENANT",
            STOPPED.minusSeconds(1),
            shownCase,
            photo("repair_case_id", shownCase));
    UUID atStop =
        action("ADD_PHOTO", "TENANT", STOPPED, shownCase, photo("repair_case_id", shownCase));

    assertEquals("KEPT_SHOWN", purge(before));
    assertEquals("KEPT_SHOWN", purge(atStop));
    assertEquals(2L, count("SELECT count(*) FROM action WHERE id IN (?, ?)", before, atStop));
  }

  /**
   * 붙은 사진 가운데 지운 사진이 있으면 누가 지웠든 남긴다(#314 C 7313832422 2번, ①·#314 규칙과 같음). 판별 실패 기록은 진행 상황·사진마다 한
   * 번만.
   */
  @Test
  void keepsWhenAnAttachedPhotoWasErasedByAnyone() {
    Instant at = STOPPED.plusSeconds(60);
    UUID note = progressNote(at);
    UUID photo = photo("progress_note_id", note);
    UUID action = action("NOTE_PROGRESS", "TENANT", at, shownCase, photo);
    jdbc.update(
        "INSERT INTO photo_visibility (photo_id, room_record_id, erased_at, erase_reason,"
            + " created_at, version) VALUES (?, ?, CURRENT_TIMESTAMP, 'THIRD_PARTY',"
            + " CURRENT_TIMESTAMP, 0)",
        photo,
        room);

    assertEquals("KEPT_REFERENCED", purge(action));
    assertEquals("KEPT_REFERENCED", purge(action));

    assertEquals(1L, count("SELECT count(*) FROM action WHERE id = ?", action));
    assertEquals(1L, count("SELECT count(*) FROM photo WHERE id = ?", photo));
    assertEquals(1L, audited("PROGRESS_NOTE", note, "WITHDRAWAL_KEPT"));
    assertEquals(1L, audited("PHOTO", photo, "WITHDRAWAL_KEPT"));
    assertEquals(0L, count("SELECT count(*) FROM deletion_log WHERE target_id = ?", action));
  }

  /** 생기지 않아야 하는 참조(진행 상황 답)가 붙어 있으면 지우지 않고 남긴다(안전 조건, KEEP-4j). */
  @Test
  void keepsProgressNoteThatWasAnswered() {
    Instant at = STOPPED.plusSeconds(60);
    UUID note = progressNote(at);
    UUID action = action("NOTE_PROGRESS", "TENANT", at, shownCase);
    jdbc.update(
        "INSERT INTO progress_note_response (id, room_record_id, progress_note_id, side, answer,"
            + " created_at, version) VALUES (gen_random_uuid(), ?, ?, 'LANDLORD', 'ACK',"
            + " CURRENT_TIMESTAMP, 0)",
        room,
        note);

    assertEquals("KEPT_REFERENCED", purge(action));
    assertEquals(1L, count("SELECT count(*) FROM progress_note WHERE id = ?", note));
  }

  /** ① 대상 목록에 든 수리 건의 행동은 ①이 건째로 맡으므로 지우지 않고 남긴다(C 6143801504). 감사는 ①이 건 단위로 남겨 ②는 남기지 않는다. */
  @Test
  void leavesActionOfListedDraftCaseToTheDraftPurge() {
    UUID draft = repair(room);
    jdbc.update(
        "INSERT INTO withdrawal_purge_target (id, member_id, room_record_id, target_kind, target_id,"
            + " withdrawn_at, created_at) VALUES (gen_random_uuid(), gen_random_uuid(), ?,"
            + " 'REPAIR_CASE', ?, now(), now())",
        room,
        draft);
    UUID photo = photo("repair_case_id", draft);
    UUID onDraft = action("ADD_PHOTO", "TENANT", STOPPED.plusSeconds(1), draft, photo);

    assertEquals("KEPT_REFERENCED", purge(onDraft));

    assertEquals(1L, count("SELECT count(*) FROM photo WHERE id = ?", photo));
    assertEquals(
        0L, count("SELECT count(*) FROM deletion_log WHERE target_id IN (?, ?)", onDraft, photo));
  }

  /**
   * 연결 전에 상대가 만든 수리 건은 연결 뒤 보여도 공개 시각이 비어 있을 수 있다(#716 전). ① 대상이 아니므로 탈퇴자가 자기 공유 중단 뒤 그 건에 남긴 진행
   * 상황·사진은 ②가 지운다. 공개 시각만 보고 ①에 맡기면 아무도 지우지 않는다(C 6143801504 회귀 시험).
   */
  @Test
  void deletesProgressOnCounterpartsCaseWhoseShownTimeIsEmpty() {
    UUID landlordCase = repair(room);
    jdbc.update(
        "UPDATE repair_case SET created_by_side = 'LANDLORD', first_shown_at = NULL WHERE id = ?",
        landlordCase);
    Instant at = STOPPED.plusSeconds(60);
    UUID note =
        jdbc.queryForObject(
            "INSERT INTO progress_note (id, room_record_id, repair_case_id, side, text, created_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 'TENANT', '부품 기다리는 중', ?) RETURNING id",
            UUID.class,
            room,
            landlordCase,
            Timestamp.from(at));
    UUID photo = photo("progress_note_id", note);
    UUID action = action("NOTE_PROGRESS", "TENANT", at, landlordCase, photo);

    assertEquals("DELETED", purge(action));

    assertEquals(0L, count("SELECT count(*) FROM action WHERE id = ?", action));
    assertEquals(0L, count("SELECT count(*) FROM progress_note WHERE id = ?", note));
    assertEquals(0L, count("SELECT count(*) FROM photo WHERE id = ?", photo));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", landlordCase));
    assertEquals(1L, audited("PROGRESS_NOTE", note, "WITHDRAWAL"));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key = ?",
            "s3-delete:" + originalKey(photo)));
  }

  /**
   * 진행 상황 행이 없거나 여러 줄인 {@code NOTE_PROGRESS}는 거절하고 아무것도 지우지 않는다(B 4762900740, 원칙 8). 행동만 지우고 진행
   * 상황·사진을 남기거나, 여러 줄 가운데 하나를 조용히 고르지 않는다.
   */
  @Test
  void refusesProgressActionWithoutItsNote() {
    UUID photo = photo("repair_case_id", shownCase);
    UUID action = action("NOTE_PROGRESS", "TENANT", STOPPED.plusSeconds(60), shownCase, photo);

    assertRefused(action, "progress note of action " + action + " not found");

    assertNothingDeleted(action, photo);
  }

  @Test
  void refusesProgressActionWithAmbiguousNote() {
    Instant at = STOPPED.plusSeconds(60);
    UUID first = progressNote(at);
    UUID second = progressNote(at);
    UUID photo = photo("progress_note_id", first);
    UUID action = action("NOTE_PROGRESS", "TENANT", at, shownCase, photo);

    assertRefused(action, "progress note of action " + action + " is not unique");

    assertNothingDeleted(action, photo);
    assertEquals(2L, count("SELECT count(*) FROM progress_note WHERE id IN (?, ?)", first, second));
  }

  private void assertNothingDeleted(UUID action, UUID photo) {
    assertEquals(1L, count("SELECT count(*) FROM action WHERE id = ?", action));
    assertEquals(1L, count("SELECT count(*) FROM photo WHERE id = ?", photo));
    assertEquals(
        0L, count("SELECT count(*) FROM deletion_log WHERE target_id IN (?, ?)", action, photo));
    assertEquals(
        0L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key = ?",
            "s3-delete:" + originalKey(photo)));
  }

  @Test
  void refusesUnknownTypeAndAuthorNotWithdrawn() {
    UUID register = action("REGISTER", "TENANT", STOPPED.plusSeconds(2), shownCase);
    UUID landlords =
        action(
            "ADD_PHOTO",
            "LANDLORD",
            STOPPED.plusSeconds(3),
            shownCase,
            photo("repair_case_id", shownCase));

    assertRefused(register, "unknown withdrawal stopped action type");
    assertRefused(landlords, "has not withdrawn");
    jdbc.execute("SAVEPOINT before_null");
    var error =
        assertThrows(
            DataAccessException.class,
            () ->
                jdbc.queryForObject(
                    "SELECT purge_withdrawal_stopped(?, ?, NULL)", String.class, room, register));
    assertTrue(error.getMessage().contains("audit timestamp is required"), error::getMessage);
    jdbc.execute("ROLLBACK TO SAVEPOINT before_null");
  }

  private void assertRefused(UUID action, String message) {
    jdbc.execute("SAVEPOINT before_refusal");
    var error = assertThrows(DataAccessException.class, () -> purge(action));
    assertTrue(error.getMessage().contains(message), error::getMessage);
    jdbc.execute("ROLLBACK TO SAVEPOINT before_refusal");
  }

  private String purge(UUID action) {
    return jdbc.queryForObject(
        "SELECT purge_withdrawal_stopped(?, ?, CURRENT_TIMESTAMP)", String.class, room, action);
  }

  private long audited(String kind, UUID target, String reason) {
    return count(
        "SELECT count(*) FROM deletion_log WHERE target_kind = ? AND target_id = ? AND reason = ?",
        kind,
        target,
        reason);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, email, status, created_at, version)"
            + " VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id,
        id + "@test.local");
    return id;
  }

  private void party(String side, UUID member, String status, Instant stoppedAt) {
    jdbc.update(
        "INSERT INTO party (id, room_record_id, side, member_id, status, sharing_stopped_at,"
            + " created_at, version) VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side,
        member,
        status,
        stoppedAt == null ? null : Timestamp.from(stoppedAt));
  }

  private UUID progressNote(Instant at) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO progress_note (id, room_record_id, repair_case_id, side, text, created_at)"
            + " VALUES (?, ?, ?, 'TENANT', '부품 기다리는 중', ?)",
        id,
        room,
        shownCase,
        Timestamp.from(at));
    return id;
  }

  private UUID photo(String column, UUID target) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO photo (id, room_record_id, "
            + column
            + ", stage, uploaded_by_side, original_key, thumb_key, original_sha256, thumb_sha256,"
            + " size_bytes, created_at) VALUES (?, ?, ?, 'PROGRESS', 'TENANT', ?, ?, ?, ?, 1,"
            + " CURRENT_TIMESTAMP)",
        id,
        room,
        target,
        originalKey(id),
        "photos/" + room + "/" + id + "/thumb.jpg",
        "0".repeat(64),
        "0".repeat(64));
    return id;
  }

  private String originalKey(UUID photo) {
    return "photos/" + room + "/" + photo + "/original.jpg";
  }

  /**
   * 행동 하나. 사진이 있으면 payload {@code photos}에 넣는다(행동 기록이 사진 지문을 담는 모양, {@code ActionPhotos.attached}).
   */
  private UUID action(String type, String side, Instant at, UUID repairCase, UUID... photos) {
    UUID id = UUID.randomUUID();
    long next = seq.incrementAndGet();
    byte[] prev = new byte[32];
    byte[] hash = new byte[32];
    prev[0] = (byte) (next - 1);
    hash[0] = (byte) next;
    StringBuilder payload = new StringBuilder("{\"photos\": [");
    for (int i = 0; i < photos.length; i++) {
      payload
          .append(i == 0 ? "" : ", ")
          .append("{\"photoId\": \"")
          .append(photos[i])
          .append("\", \"originalSha256\": \"")
          .append("0".repeat(64))
          .append("\", \"sortOrder\": ")
          .append(i)
          .append('}');
    }
    payload.append("]}");
    jdbc.update(
        "INSERT INTO action (id, room_record_id, room_seq, prev_hash, hash, actor_side, actor_key,"
            + " type, idempotency_key, request_id, hash_version, created_at, repair_case_id, payload)"
            + " VALUES (?, ?, ?, ?, ?, ?, 'test', ?, ?, gen_random_uuid(), 1, ?, ?, ?::jsonb)",
        id,
        room,
        next,
        prev,
        hash,
        side,
        type,
        id.toString(),
        Timestamp.from(at),
        repairCase,
        payload.toString());
    return id;
  }

  private void chainHead() {
    jdbc.update(
        "INSERT INTO action_chain_head (id, room_record_id, last_seq, last_hash, created_at, version)"
            + " SELECT gen_random_uuid(), room_record_id, room_seq, hash, CURRENT_TIMESTAMP, 0"
            + " FROM action WHERE room_record_id = ? ORDER BY room_seq DESC LIMIT 1",
        room);
  }
}
