package com.chilsuitjo.back;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/** 탈퇴 부분 삭제 함수(V37 {@code state.purge_withdrawal_draft}, 05 2-10 ①, 06 KEEP-4b·4j). */
class WithdrawalDraftPurgeSchemaTest extends SchemaTestSupport {
  private final AtomicLong seq = new AtomicLong();

  @Test
  void deletesUnshownDraftWithChildrenActionsAndLeavesAuditFileJobAndChainHead() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID shown = repair(room);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    UUID kept = action(room, "repair_case_id", shown, "TENANT", "REGISTER");
    UUID draft = repair(room);
    stopCounterpartSharing(room); // 지불이 상대에게 보이지 않은 경우(상대가 공유를 그만둔 뒤 기록)
    UUID registered = action(room, "repair_case_id", draft, "TENANT", "REGISTER");
    UUID photo = photo(room, "repair_case_id", draft, "TENANT");
    UUID added = action(room, "photo_id", photo, "TENANT", "ADD_PHOTO");
    UUID payment = payment(room, draft, "TENANT");
    UUID recorded = action(room, "payment_id", payment, "TENANT", "RECORD_PAYMENT");
    chainHead(room);
    Map<String, Object> before =
        jdbc.queryForMap(
            "SELECT last_seq, last_hash FROM action_chain_head WHERE room_record_id = ?", room);
    Map<String, Object> original =
        jdbc.queryForMap("SELECT room_seq, prev_hash, hash FROM action WHERE id = ?", added);
    // 함수가 이전 값으로 되돌리는지 보려고 먼저 정해 둔다(세션에 따라 정해지지 않았거나 빈 값일 수 있음, PurgePermissionSchemaTest와 같음)
    jdbc.execute("SET LOCAL app.purge = 'off'");

    assertEquals("DELETED", purge(room, "REPAIR_CASE", draft));

    assertEquals(0L, count("SELECT count(*) FROM repair_case WHERE id = ?", draft));
    assertEquals(0L, count("SELECT count(*) FROM repair_content WHERE repair_case_id = ?", draft));
    assertEquals(0L, count("SELECT count(*) FROM payment WHERE id = ?", payment));
    assertEquals(0L, count("SELECT count(*) FROM payment_version WHERE payment_id = ?", payment));
    assertEquals(0L, count("SELECT count(*) FROM photo WHERE id = ?", photo));
    for (UUID gone : new UUID[] {registered, added, recorded}) {
      assertEquals(0L, count("SELECT count(*) FROM action WHERE id = ?", gone));
      assertEquals(
          1L,
          count(
              "SELECT count(*) FROM deletion_log WHERE target_kind = 'ACTION' AND target_id = ?"
                  + " AND reason = 'WITHDRAWAL' AND chain_room_id = ?",
              gone,
              room));
    }
    Map<String, Object> audit =
        jdbc.queryForMap(
            "SELECT room_seq, prev_hash, action_hash FROM deletion_log WHERE target_id = ?", added);
    assertEquals(original.get("room_seq"), audit.get("room_seq"));
    assertArrayEquals((byte[]) original.get("prev_hash"), (byte[]) audit.get("prev_hash"));
    assertArrayEquals((byte[]) original.get("hash"), (byte[]) audit.get("action_hash"));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_kind = 'PHOTO' AND target_id = ?",
            photo));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_kind = 'REPAIR_CASE' AND target_id = ?",
            draft));
    assertEquals(
        5L,
        count(
            "SELECT count(*) FROM outbox o JOIN deletion_log d ON o.dedupe_key = 'audit:' || d.id"
                + " WHERE o.kind = 'AUDIT_WRITE' AND d.target_id IN (?, ?, ?, ?, ?)",
            registered,
            added,
            recorded,
            photo,
            draft));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key = ?"
                + " AND payload->>'originalKey' = ? AND payload->>'thumbKey' = ?",
            "s3-delete:" + originalKey(room, photo),
            originalKey(room, photo),
            thumbKey(room, photo)));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", shown));
    assertEquals(1L, count("SELECT count(*) FROM action WHERE id = ?", kept));
    Map<String, Object> after =
        jdbc.queryForMap(
            "SELECT last_seq, last_hash FROM action_chain_head WHERE room_record_id = ?", room);
    assertEquals(before.get("last_seq"), after.get("last_seq"));
    assertArrayEquals((byte[]) before.get("last_hash"), (byte[]) after.get("last_hash"));
    assertEquals("off", jdbc.queryForObject("SELECT current_setting('app.purge')", String.class));
    assertEquals("NOT_FOUND", purge(room, "REPAIR_CASE", draft));
  }

  @Test
  void deletesUnshownPaymentDraftUnderShownCase() {
    UUID room = connectedRoom("WITHDRAWN");
    stopCounterpartSharing(room);
    UUID shown = repair(room);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    UUID payment = payment(room, shown, "TENANT");
    action(room, "payment_id", payment, "TENANT", "RECORD_PAYMENT");

    assertEquals("DELETED", purge(room, "PAYMENT", payment));

    assertEquals(0L, count("SELECT count(*) FROM payment WHERE id = ?", payment));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", shown));
  }

  /**
   * #692·#716 전 지불(C 6132480824): 상대가 연결돼 볼 수 있었어도 공개 시각이 비어 있다. 지불과 그 증빙 사진은 지우지 않고 남기고, 그런 지불이 딸린
   * 수리 건 초안도 남긴다. 파일 삭제 줄도 만들지 않는다.
   */
  @Test
  void keepsPaymentTheCounterpartCouldSeeAndItsProofPhoto() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID shown = repair(room);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    UUID payment = payment(room, shown, "TENANT");
    UUID proof = photo(room, "payment_id", payment, "TENANT");
    UUID draft = repair(room);
    UUID underDraft = payment(room, draft, "TENANT");

    assertEquals("KEPT_REFERENCED", purge(room, "PAYMENT", payment));
    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", draft));

    assertEquals(2L, count("SELECT count(*) FROM payment WHERE id IN (?, ?)", payment, underDraft));
    assertEquals(1L, count("SELECT count(*) FROM photo WHERE id = ?", proof));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", draft));
    assertEquals(
        0L,
        count(
            "SELECT count(*) FROM outbox WHERE kind = 'S3_DELETE' AND dedupe_key = ?",
            "s3-delete:" + originalKey(room, proof)));
    assertEquals(
        0L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_id = ? AND reason = 'WITHDRAWAL'",
            proof));
  }

  /** 상대가 공유를 그만두기 전에 기록한 지불은 그때 보였으므로 남긴다. 그만둔 뒤 기록한 지불만 초안이다. */
  @Test
  void keepsPaymentRecordedBeforeCounterpartStoppedSharing() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID shown = repair(room);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    UUID before = payment(room, shown, "TENANT");
    jdbc.update(
        "UPDATE party SET status = 'SHARING_STOPPED',"
            + " sharing_stopped_at = CURRENT_TIMESTAMP + interval '1 hour'"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    assertEquals("KEPT_REFERENCED", purge(room, "PAYMENT", before));
    assertEquals(1L, count("SELECT count(*) FROM payment WHERE id = ?", before));
  }

  /** 상대 자리를 지금 공유를 그만둔 채로 두고, 그 시각을 이 시험의 기록들(트랜잭션 시각)보다 앞에 둔다. */
  private void stopCounterpartSharing(UUID room) {
    jdbc.update(
        "UPDATE party SET status = 'SHARING_STOPPED',"
            + " sharing_stopped_at = CURRENT_TIMESTAMP - interval '1 hour'"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
  }

  @Test
  void deletesDraftInspectionWithItemsAndVersions() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID inspection = inspection(room, "TENANT");
    UUID item = item(room, inspection, "TENANT");
    action(room, "inspection_id", inspection, "TENANT", "START_INSPECTION");
    action(room, "inspection_item_id", item, "TENANT", "ADD_ITEM");
    photo(room, "inspection_item_id", item, "TENANT");

    assertEquals("DELETED", purge(room, "INSPECTION", inspection));

    assertEquals(0L, count("SELECT count(*) FROM inspection WHERE id = ?", inspection));
    assertEquals(0L, count("SELECT count(*) FROM inspection_item WHERE id = ?", item));
    assertEquals(
        0L,
        count("SELECT count(*) FROM inspection_item_version WHERE inspection_item_id = ?", item));
    assertEquals(0L, count("SELECT count(*) FROM photo WHERE inspection_item_id = ?", item));
  }

  @Test
  void keepsShownHead() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID shown = repair(room);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);

    assertEquals("KEPT_SHOWN", purge(room, "REPAIR_CASE", shown));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", shown));
  }

  @Test
  void keepsDraftThatSettlementItemCandidatePointsTo() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID draft = repair(room);
    UUID settlement = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO settlement (id, room_record_id, deposit_status, created_at, version)"
            + " VALUES (?, ?, 'NOT_ENTERED', CURRENT_TIMESTAMP, 0)",
        settlement,
        room);
    jdbc.update(
        "INSERT INTO settlement_item (id, room_record_id, settlement_id, source, repair_case_id,"
            + " category, status, created_at, version)"
            + " VALUES (?, ?, ?, 'REPAIR', ?, '수리', 'PENDING', CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        settlement,
        draft);

    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", draft));
    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", draft));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", draft));
    // 판별 실패는 머리 종류·WITHDRAWAL_KEPT로 한 번만(#775 Q3). ACTION 줄은 남기지 않는다(#760 체인 검증)
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log WHERE target_id = ? AND target_kind = 'REPAIR_CASE'"
                + " AND reason = 'WITHDRAWAL_KEPT' AND room_seq IS NULL",
            draft));
    assertEquals(1L, count("SELECT count(*) FROM deletion_log WHERE target_id = ?", draft));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM outbox o JOIN deletion_log d ON o.dedupe_key = 'audit:' || d.id"
                + " WHERE o.kind = 'AUDIT_WRITE' AND d.target_id = ?",
            draft));
  }

  /** 05 2-10 목록에 없던 수리 건 참조(#775 B): 보충(어느 측이든)·링크·다른 건의 재발. 붙어 있으면 FK로도 지울 수 없어 남긴다. */
  @Test
  void keepsDraftWithSupplementLinkOrRecurrence() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID supplemented = repair(room);
    jdbc.update(
        "INSERT INTO supplement (id, room_record_id, repair_case_id, side, description, created_at)"
            + " VALUES (?, ?, ?, 'TENANT', '더', CURRENT_TIMESTAMP)",
        UUID.randomUUID(),
        room,
        supplemented);
    UUID linked = repair(room);
    UUID issuer = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, email, status, created_at, version)"
            + " VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        issuer,
        issuer + "@test.local");
    jdbc.update(
        "INSERT INTO link (id, room_record_id, kind, party_id, repair_case_id, token_hash,"
            + " issued_by_member_id, created_at, version)"
            + " VALUES (?, ?, 'INVITE', ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        jdbc.queryForObject(
            "SELECT id FROM party WHERE room_record_id = ? AND side = 'LANDLORD'",
            UUID.class,
            room),
        linked,
        UUID.randomUUID().toString(),
        issuer);
    UUID recurred = repair(room);
    UUID later = repair(room);
    jdbc.update("UPDATE repair_case SET previous_case_id = ? WHERE id = ?", recurred, later);

    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", supplemented));
    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", linked));
    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", recurred));
  }

  @Test
  void deletesUnshownRecurrenceDraftAndKeepsThePreviousDoneCase() {
    // 재발(REP-5d, #918): 탈퇴하는 측이 상대에게 보이지 않게 남긴 재발 건은 초안으로 지워지고, 그 건이 가리키던 이전 건은 그대로다
    UUID room = connectedRoom("WITHDRAWN");
    UUID previous = repair(room);
    jdbc.update(
        "UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP, status = 'DONE',"
            + " closed_by = 'BOTH' WHERE id = ?",
        previous);
    action(room, "repair_case_id", previous, "TENANT", "REGISTER");
    stopCounterpartSharing(room);
    UUID recurrence = repair(room);
    jdbc.update("UPDATE repair_case SET previous_case_id = ? WHERE id = ?", previous, recurrence);
    action(room, "repair_case_id", recurrence, "TENANT", "REGISTER");

    assertEquals("DELETED", purge(room, "REPAIR_CASE", recurrence));

    assertEquals(0L, count("SELECT count(*) FROM repair_case WHERE id = ?", recurrence));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM repair_case WHERE id = ? AND status = 'DONE'"
                + " AND closed_by = 'BOTH' AND first_shown_at IS NOT NULL",
            previous));
    assertEquals(
        1L, count("SELECT count(*) FROM repair_content WHERE repair_case_id = ?", previous));
    // 이전 건은 보인 기록이라 그 자체로는 지울 대상이 아니다
    assertEquals("KEPT_SHOWN", purge(room, "REPAIR_CASE", previous));
  }

  @Test
  void keepsDraftWhenCounterpartActedOnIt() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID draft = repair(room);
    action(room, "repair_case_id", draft, "LANDLORD", "RESPOND_DEFECT");

    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", draft));
    assertEquals(1L, count("SELECT count(*) FROM repair_case WHERE id = ?", draft));
  }

  @Test
  void keepsDraftWithResponseRequest() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID draft = repair(room);
    request(room, "DEFECT_CONFIRM", draft, "WAITING", "TENANT");

    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", draft));
  }

  @Test
  void keepsDraftWithErasedPhoto() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID draft = repair(room);
    UUID photo = photo(room, "repair_case_id", draft, "TENANT");
    jdbc.update(
        "INSERT INTO photo_visibility (photo_id, room_record_id, erased_at, erase_reason,"
            + " created_at, version) VALUES (?, ?, CURRENT_TIMESTAMP, 'PRIVACY', CURRENT_TIMESTAMP, 0)",
        photo,
        room);

    assertEquals("KEPT_REFERENCED", purge(room, "REPAIR_CASE", draft));
  }

  /**
   * V45(#775 5번, D 7333480565): 같은 탈퇴가 증빙 파일을 먼저 지운({@code WITHDRAWAL}) 보인 적 없는 지불은 지우고, 개인정보로
   * 지운({@code PRIVACY}) 사진이 있는 초안은 그대로 남긴다. 탈퇴 때 넣은 파일 삭제 줄과 같은 키라 줄이 늘지 않는다.
   */
  @Test
  void deletesDraftWhoseProofWasErasedOnWithdrawalButKeepsPrivacyErased() {
    UUID room = connectedRoom("WITHDRAWN");
    stopCounterpartSharing(room);
    UUID shown = repair(room);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);
    UUID withdrawn = payment(room, shown, "TENANT");
    UUID withdrawnProof = photo(room, "payment_id", withdrawn, "TENANT");
    erased(room, withdrawnProof, "WITHDRAWAL");
    jdbc.update(
        "INSERT INTO outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,"
            + " created_at, version) VALUES (?, 'S3_DELETE', ?, '{}'::jsonb, 'PENDING', 0,"
            + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        "s3-delete:" + originalKey(room, withdrawnProof));
    UUID privacy = payment(room, shown, "TENANT");
    UUID privacyProof = photo(room, "payment_id", privacy, "TENANT");
    erased(room, privacyProof, "PRIVACY");

    assertEquals("DELETED", purge(room, "PAYMENT", withdrawn));
    assertEquals("KEPT_REFERENCED", purge(room, "PAYMENT", privacy));

    assertEquals(0L, count("SELECT count(*) FROM payment WHERE id = ?", withdrawn));
    assertEquals(0L, count("SELECT count(*) FROM photo WHERE id = ?", withdrawnProof));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM deletion_log"
                + " WHERE target_kind = 'PHOTO' AND target_id = ? AND reason = 'WITHDRAWAL'",
            withdrawnProof));
    assertEquals(
        1L,
        count(
            "SELECT count(*) FROM outbox WHERE dedupe_key = ?",
            "s3-delete:" + originalKey(room, withdrawnProof)));
    assertEquals(1L, count("SELECT count(*) FROM payment WHERE id = ?", privacy));
    assertEquals(1L, count("SELECT count(*) FROM photo WHERE id = ?", privacyProof));
  }

  private void erased(UUID room, UUID photo, String reason) {
    jdbc.update(
        "INSERT INTO photo_visibility (photo_id, room_record_id, erased_at, erase_reason,"
            + " created_at, version) VALUES (?, ?, CURRENT_TIMESTAMP, ?, CURRENT_TIMESTAMP, 0)",
        photo,
        room,
        reason);
  }

  @Test
  void refusesWhenAuthorHasNotWithdrawn() {
    UUID room = connectedRoom("CONNECTED");
    UUID draft = repair(room);

    var error = assertThrows(DataAccessException.class, () -> purge(room, "REPAIR_CASE", draft));
    assertTrue(error.getMessage().contains("has not withdrawn"), error::getMessage);
  }

  @Test
  void refusesRoomCounterpartNeverConnected() {
    UUID room = room();
    party(room, "TENANT", "WITHDRAWN");
    UUID draft = repair(room);

    var error = assertThrows(DataAccessException.class, () -> purge(room, "REPAIR_CASE", draft));
    assertTrue(error.getMessage().contains("never connected"), error::getMessage);
  }

  @Test
  void refusesMissingTimestampAndUnknownKind() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID draft = repair(room);

    assertThrows(
        DataAccessException.class,
        () ->
            jdbc.queryForObject(
                "SELECT purge_withdrawal_draft(?, 'REPAIR_CASE', ?, NULL)",
                String.class,
                room,
                draft));
    assertThrows(DataAccessException.class, () -> purge(room, "PROPOSAL", draft));
  }

  @Test
  void appRoleCannotExecuteByDefault() {
    UUID room = connectedRoom("WITHDRAWN");
    UUID draft = repair(room);
    String app = "test_app_" + UUID.randomUUID().toString().replace("-", "");
    jdbc.execute("CREATE ROLE " + app + " NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE");
    jdbc.execute("GRANT USAGE ON SCHEMA state, record, log TO " + app);
    assertFalse(
        jdbc.queryForObject(
            "SELECT has_function_privilege(?,"
                + " 'state.purge_withdrawal_draft(uuid, text, uuid, timestamptz)', 'EXECUTE')",
            Boolean.class,
            app));
    jdbc.execute("SET LOCAL ROLE " + app);

    var error = assertThrows(DataAccessException.class, () -> purge(room, "REPAIR_CASE", draft));
    assertTrue(
        error
            .getMostSpecificCause()
            .getMessage()
            .contains("permission denied for function purge_withdrawal_draft"),
        error.getMostSpecificCause()::getMessage);
  }

  private String purge(UUID room, String kind, UUID target) {
    return jdbc.queryForObject(
        "SELECT purge_withdrawal_draft(?, ?, ?, CURRENT_TIMESTAMP)",
        String.class,
        room,
        kind,
        target);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  /** 상대가 연결된 적 있는 호실. 세입자(초안을 만든 측) 자리는 {@code tenantStatus}, 집주인은 연결됨. */
  private UUID connectedRoom(String tenantStatus) {
    UUID room = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    party(room, "TENANT", tenantStatus);
    party(room, "LANDLORD", "CONNECTED");
    return room;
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

  private UUID action(UUID room, String column, UUID target, String side, String type) {
    UUID id = UUID.randomUUID();
    long next = seq.incrementAndGet();
    byte[] prev = new byte[32];
    byte[] hash = new byte[32];
    prev[0] = (byte) (next - 1);
    hash[0] = (byte) next;
    jdbc.update(
        "INSERT INTO action (id, room_record_id, room_seq, prev_hash, hash, actor_side, actor_key,"
            + " type, idempotency_key, request_id, hash_version, created_at, "
            + column
            + ") VALUES (?, ?, ?, ?, ?, ?, 'test', ?, ?, gen_random_uuid(), 1, CURRENT_TIMESTAMP, ?)",
        id,
        room,
        next,
        prev,
        hash,
        side,
        type,
        id.toString(),
        target);
    return id;
  }

  private void chainHead(UUID room) {
    jdbc.update(
        "INSERT INTO action_chain_head (id, room_record_id, last_seq, last_hash, created_at, version)"
            + " SELECT gen_random_uuid(), room_record_id, room_seq, hash, CURRENT_TIMESTAMP, 0"
            + " FROM action WHERE room_record_id = ? ORDER BY room_seq DESC LIMIT 1",
        room);
  }

  private UUID photo(UUID room, String column, UUID target, String side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO photo (id, room_record_id, "
            + column
            + ", stage, uploaded_by_side, original_key, thumb_key, original_sha256, thumb_sha256,"
            + " size_bytes, created_at) VALUES (?, ?, ?, 'BEFORE', ?, ?, ?, ?, ?, 1, CURRENT_TIMESTAMP)",
        id,
        room,
        target,
        side,
        originalKey(room, id),
        thumbKey(room, id),
        "0".repeat(64),
        "0".repeat(64));
    return id;
  }

  private static String originalKey(UUID room, UUID photo) {
    return "photos/" + room + "/" + photo + "/original.jpg";
  }

  private static String thumbKey(UUID room, UUID photo) {
    return "photos/" + room + "/" + photo + "/thumb.jpg";
  }

  private UUID payment(UUID room, UUID repair, String side) {
    UUID id = UUID.randomUUID();
    UUID version = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO payment (id, room_record_id, repair_case_id, current_version_id,"
            + " confirm_strength, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'ONE_SIDE', CURRENT_TIMESTAMP, 0)",
        id,
        room,
        repair,
        version);
    jdbc.update(
        "INSERT INTO payment_version (id, room_record_id, payment_id, no, payer_kind, payee_kind,"
            + " amount, paid_on, recorded_by_side, created_at)"
            + " VALUES (?, ?, ?, 1, 'TENANT', 'VENDOR', 10000, CURRENT_DATE, ?, CURRENT_TIMESTAMP)",
        version,
        room,
        id,
        side);
    return id;
  }

  private UUID inspection(UUID room, String side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO inspection (id, room_record_id, kind, author_side, status, created_at, version)"
            + " VALUES (?, ?, 'MOVE_IN', ?, 'DRAFT', CURRENT_TIMESTAMP, 0)",
        id,
        room,
        side);
    return id;
  }

  private UUID item(UUID room, UUID inspection, String side) {
    UUID id = UUID.randomUUID();
    UUID version = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO inspection_item (id, room_record_id, inspection_id, current_version_id, status,"
            + " added_by_side, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'PENDING', ?, CURRENT_TIMESTAMP, 0)",
        id,
        room,
        inspection,
        version,
        side);
    jdbc.update(
        "INSERT INTO inspection_item_version (id, room_record_id, inspection_item_id, no, room_part_id,"
            + " description, created_at) VALUES (?, ?, ?, 1, ?, '벽지 얼룩', CURRENT_TIMESTAMP)",
        version,
        room,
        id,
        part(room));
    return id;
  }
}
