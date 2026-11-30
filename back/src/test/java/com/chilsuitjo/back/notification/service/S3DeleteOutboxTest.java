package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** 지운 사진 파일 삭제 줄(06 PHO-5b·5d). 실제 PostgreSQL에서 행동 트랜잭션과 함께 커밋·롤백되는지 본다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class S3DeleteOutboxTest {

  private static final Instant NOW = Instant.parse("2026-11-30T03:00:00.123456Z");

  @Autowired private S3DeleteOutbox deletes;
  @Autowired private OutboxRepository outbox;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;

  private final String original = "photos/" + UUID.randomUUID() + "/a/original.jpg";
  private final String thumb = original.replace("original.jpg", "thumb.jpg");

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM state.outbox WHERE dedupe_key = ?", "s3-delete:" + original);
  }

  @Test
  void PHO_5b_지울_두_키를_담은_줄이_바로_꺼낼_수_있게_생긴다() {
    transaction.executeWithoutResult(status -> deletes.schedule(original, thumb, NOW));

    Map<String, Object> row = row();
    assertThat(row.get("kind")).isEqualTo("S3_DELETE");
    assertThat(row.get("status")).isEqualTo("PENDING");
    assertThat(row.get("attempts")).isEqualTo(0);
    assertThat(((Timestamp) row.get("next_attempt_at")).toInstant()).isEqualTo(NOW);
    assertThat(((Timestamp) row.get("created_at")).toInstant()).isEqualTo(NOW);
    assertThat(row.get("payload"))
        .isEqualTo("{\"thumbKey\": \"" + thumb + "\", \"originalKey\": \"" + original + "\"}");
  }

  @Test
  void PHO_5d_행동이_롤백되면_줄도_남지_않는다() {
    transaction.executeWithoutResult(status -> {
      deletes.schedule(original, thumb, NOW);
      status.setRollbackOnly();
    });

    assertThat(rows()).isEmpty();
  }

  @Test
  void 행동_트랜잭션_없이는_부를_수_없다() {
    assertThatThrownBy(() -> deletes.schedule(original, thumb, NOW))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(rows()).isEmpty();
  }

  @Test
  void 문자_작업자는_파일_삭제_줄을_가져가지_않는다() {
    transaction.executeWithoutResult(status -> deletes.schedule(original, thumb, NOW));

    List<UUID> taken =
        transaction.execute(status ->
            outbox.lockDueSms(NOW.plusSeconds(60), 1000).stream().map(o -> o.getId()).toList());

    assertThat(taken).doesNotContain((UUID) row().get("id"));
  }

  private Map<String, Object> row() {
    return jdbc.queryForMap(
        "SELECT id, kind, status, attempts, next_attempt_at, created_at, payload::text AS payload"
            + " FROM state.outbox WHERE dedupe_key = ?",
        "s3-delete:" + original);
  }

  private List<Map<String, Object>> rows() {
    return jdbc.queryForList(
        "SELECT id FROM state.outbox WHERE dedupe_key = ?", "s3-delete:" + original);
  }
}
