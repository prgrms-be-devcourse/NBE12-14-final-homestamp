package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;

/**
 * 행동 기록에는 수정·삭제가 없고, 기록에는 회원 ID만 둔다(03 5장 불변식 1, 05 0장). 앱이 아니라 DB가 막는지를 본다. TRUNCATE는 {@link
 * AppendOnlyTruncateSchemaTest}가 본다.
 */
@Tag("invariant-01")
class AppendOnlyRowSchemaTest extends SchemaTestSupport {

  /** 행 하나하나의 UPDATE·DELETE 앞에서 도는 트리거(BEFORE + ROW + UPDATE + DELETE, pg_trigger.tgtype 비트). */
  private static final int BEFORE_ROW_UPDATE_OR_DELETE = 2 | 1 | 16 | 8;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "record.action",
        "record.member_acknowledgement",
        "record.repair_content",
        "record.cause_note",
        "record.progress_note",
        "record.supplement",
        "record.payment_version",
        "record.proposal",
        "record.proposal_line",
        "record.inspection_item_version",
        "record.settlement_transfer_version",
        "record.photo",
        "log.deletion_log",
        "log.audit_write_check"
      })
  void 덧붙이기만_하는_테이블은_행마다_수정과_삭제를_막는_트리거가_켜져_있다(String table) {
    Boolean guarded =
        jdbc.queryForObject(
            """
            SELECT EXISTS (
              SELECT 1 FROM pg_trigger
              WHERE tgrelid = ?::regclass AND NOT tgisinternal AND tgenabled = 'O'
                AND tgtype = ? AND tgfoid = 'record.forbid_change()'::regprocedure
            )
            """,
            Boolean.class,
            table,
            BEFORE_ROW_UPDATE_OR_DELETE);

    assertThat(guarded).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"type", "reason", "created_at", "actor_key", "hash"})
  void 행동_기록은_어느_칸도_고칠_수_없다(String column) {
    UUID action = action(room());

    assertThatThrownBy(() ->
            jdbc.update(
                "UPDATE action SET " + column + " = " + changed(column) + " WHERE id = ?", action))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("UPDATE on action is not allowed (append-only)");
  }

  @Test
  void 행동_기록은_삭제_표시_없이_지울_수_없다() {
    UUID action = action(room());

    assertThatThrownBy(() -> jdbc.update("DELETE FROM action WHERE id = ?", action))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("DELETE on action is not allowed (append-only)");
  }

  @Test
  void 행동_기록에는_이름이나_연락처를_담는_칸이_없고_사람은_회원_ID로만_가리킨다() {
    List<String> columns =
        jdbc.queryForList(
            """
            SELECT column_name FROM information_schema.columns
            WHERE table_schema = 'record' AND table_name = 'action'
            """,
            String.class);

    assertThat(columns)
        .isNotEmpty()
        .noneMatch(name -> name.matches(".*(name|phone|nickname|email|alias|address).*"));
    assertThat(columns).contains("actor_member_id");
    assertThat(
            jdbc.queryForObject(
                """
                SELECT ccu.table_schema || '.' || ccu.table_name
                FROM information_schema.table_constraints tc
                JOIN information_schema.key_column_usage kcu
                  ON tc.constraint_name = kcu.constraint_name
                 AND tc.constraint_schema = kcu.constraint_schema
                JOIN information_schema.constraint_column_usage ccu
                  ON tc.constraint_name = ccu.constraint_name
                 AND tc.constraint_schema = ccu.constraint_schema
                WHERE tc.constraint_type = 'FOREIGN KEY' AND tc.table_schema = 'record'
                  AND tc.table_name = 'action' AND kcu.column_name = 'actor_member_id'
                """,
                String.class))
        .isEqualTo("state.member");
  }

  private UUID action(UUID room) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO action
          (id, room_record_id, room_seq, prev_hash, hash, actor_key, type, idempotency_key,
           request_id, hash_version, created_at)
        VALUES (?, ?, 1, ?, ?, 'server', 'CREATE_ROOM', ?, gen_random_uuid(), 1, CURRENT_TIMESTAMP)
        """,
        id,
        room,
        new byte[32],
        new byte[32],
        id.toString());
    return id;
  }

  private static String changed(String column) {
    return switch (column) {
      case "type" -> "'EDIT_ROOM_INFO'";
      case "created_at" -> "created_at - interval '1 day'";
      case "hash" -> "decode(repeat('01', 32), 'hex')";
      default -> "'바꾼 값'";
    };
  }
}
