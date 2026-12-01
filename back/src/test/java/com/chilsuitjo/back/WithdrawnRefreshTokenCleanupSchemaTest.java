package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * V39(#775): 이 판 전에 탈퇴해 폐기만 된 리프레시 토큰 행을 지운다. 마이그레이션은 시험 데이터보다 먼저 돌아서 V39의 {@code backfill:begin}~
 * {@code backfill:end} 부분을 그대로 다시 실행해 본다.
 */
class WithdrawnRefreshTokenCleanupSchemaTest extends SchemaTestSupport {

  @Test
  void deletesEveryTokenRowOfWithdrawnMembersOnly() throws IOException {
    UUID gone = member("WITHDRAWN");
    UUID family = UUID.randomUUID();
    UUID next = token(gone, family, null, true);
    token(gone, family, next, true); // 로테이션으로 폐기된 앞 토큰(next를 가리킴)
    token(gone, UUID.randomUUID(), null, true);
    UUID active = member("ACTIVE");
    token(active, UUID.randomUUID(), null, false);
    token(active, UUID.randomUUID(), null, true);

    jdbc.execute(cleanupSql());

    assertThat(rowsOf(gone)).isZero();
    assertThat(rowsOf(active)).isEqualTo(2L);
  }

  private long rowsOf(UUID member) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM refresh_token WHERE member_id = ?", Long.class, member);
  }

  private String cleanupSql() throws IOException {
    try (InputStream in =
        getClass()
            .getResourceAsStream("/db/migration/V39__delete_withdrawn_member_refresh_tokens.sql")) {
      String file = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      int start = file.indexOf("-- backfill:begin");
      int end = file.indexOf("-- backfill:end");
      assertThat(start).isNotNegative();
      assertThat(end).isGreaterThan(start);
      return file.substring(start, end);
    }
  }

  private UUID member(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, withdrawn_at, created_at, version)"
            + " VALUES (?, ?, CASE WHEN ? = 'WITHDRAWN' THEN CURRENT_TIMESTAMP END,"
            + " CURRENT_TIMESTAMP, 0)",
        id,
        status,
        status);
    return id;
  }

  private UUID token(UUID member, UUID family, UUID replacedBy, boolean revoked) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO refresh_token (id, member_id, family_id, token_hash, expires_at, revoked_at,"
            + " replaced_by_id, created_at, version) VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP + interval"
            + " '14 days', CASE WHEN ? THEN CURRENT_TIMESTAMP END, ?, CURRENT_TIMESTAMP, 0)",
        id,
        member,
        family,
        UUID.randomUUID().toString(),
        revoked,
        replacedBy);
    return id;
  }
}
