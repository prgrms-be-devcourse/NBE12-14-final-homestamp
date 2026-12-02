package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * V38 끝의 소급 넣기(#775 D 7311073035): V38 전에 탈퇴한 자리도 탈퇴 저장과 같은 기준으로 목록에 넣는다. 마이그레이션은 시험 데이터보다 먼저 돌아서,
 * V38 파일의 {@code backfill:begin}~{@code backfill:end} 부분을 그대로 다시 실행해 본다.
 */
class WithdrawalPurgeTargetBackfillSchemaTest extends SchemaTestSupport {

  private static final Instant WITHDRAWN_AT = Instant.parse("2026-03-01T14:59:00Z");

  @Test
  void fillsWholeRoomsAndUnshownDraftsOfWithdrawnSeatsOnce() throws IOException {
    UUID soloMember = withdrawnMember();
    UUID solo = room();
    party(solo, "TENANT", soloMember, "WITHDRAWN");
    party(solo, "LANDLORD", null, "INVITED");

    UUID sharedMember = withdrawnMember();
    UUID shared = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        shared);
    party(shared, "TENANT", sharedMember, "WITHDRAWN");
    party(shared, "LANDLORD", activeMember(), "CONNECTED");
    UUID first = repair(shared);
    UUID second = repair(shared);
    UUID shown = repair(shared);
    jdbc.update("UPDATE repair_case SET first_shown_at = CURRENT_TIMESTAMP WHERE id = ?", shown);

    UUID bothMember = withdrawnMember();
    UUID both = room();
    jdbc.update(
        "UPDATE room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        both);
    party(both, "TENANT", bothMember, "WITHDRAWN");
    party(both, "LANDLORD", withdrawnMember(), "WITHDRAWN");

    jdbc.execute(backfillSql());
    jdbc.execute(backfillSql()); // 다시 돌려도 늘지 않는다

    assertThat(targets(soloMember)).containsExactly(solo + " ROOM_RECORD " + solo);
    assertThat(targets(sharedMember))
        .containsExactlyInAnyOrder(
            shared + " REPAIR_CASE " + first, shared + " REPAIR_CASE " + second);
    assertThat(targets(bothMember)).containsExactly(both + " ROOM_RECORD " + both);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM withdrawal_purge_target WHERE member_id = ?"
                    + " AND withdrawn_at = ? AND status = 'PENDING'",
                Long.class,
                sharedMember,
                Timestamp.from(WITHDRAWN_AT)))
        .isEqualTo(2L);
  }

  private java.util.List<String> targets(UUID member) {
    return jdbc.queryForList(
        "SELECT room_record_id || ' ' || target_kind || ' ' || target_id"
            + " FROM withdrawal_purge_target WHERE member_id = ?",
        String.class,
        member);
  }

  private String backfillSql() throws IOException {
    try (InputStream in =
        getClass().getResourceAsStream("/db/migration/V38__add_withdrawal_purge_target.sql")) {
      String file = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      int start = file.indexOf("-- backfill:begin");
      int end = file.indexOf("-- backfill:end");
      assertThat(start).isNotNegative();
      assertThat(end).isGreaterThan(start);
      return file.substring(start, end);
    }
  }

  private UUID withdrawnMember() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, withdrawn_at, created_at, version)"
            + " VALUES (?, 'WITHDRAWN', ?, CURRENT_TIMESTAMP, 0)",
        id,
        Timestamp.from(WITHDRAWN_AT));
    return id;
  }

  private UUID activeMember() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void party(UUID room, String side, UUID member, String status) {
    jdbc.update(
        "INSERT INTO party (id, room_record_id, side, member_id, invite_phone, status, created_at,"
            + " version) VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side,
        member,
        status.equals("INVITED") ? "01055556666" : null,
        status);
  }
}
