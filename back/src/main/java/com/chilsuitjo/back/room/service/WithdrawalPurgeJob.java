package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.room.rule.WithdrawalPurgeDeadline;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 탈퇴 삭제 대상 목록({@code state.withdrawal_purge_target}, V38)을 한 번 훑어 지운다(#775 2번, 런북 「호출 트랜잭션」). 삭제 작업
 * 명령({@link WithdrawalPurgeCommand})이 Purge 역할 접속으로 부른다. 앱 안에서는 부르지 않는다.
 *
 * <ul>
 *   <li>아직({@code PENDING})인 줄을 ID 순으로 쪽 단위로 읽고, 줄마다 트랜잭션 하나: V37 함수({@code ROOM_RECORD}면 {@code
 *       purge_withdrawn_room}, 아니면 {@code purge_withdrawal_draft})를 부르고 돌려준 값으로 줄을 {@code DONE}으로
 *       바꾼다
 *   <li>함수가 거절(예외)하면 그 줄만 되돌리고 {@code PENDING}으로 남겨 다음 실행이 다시 한다(실패로 셈)
 *   <li>기한을 넘긴 줄도 건너뛰지 않고 지운다(#775 D 운영 계약 4)
 *   <li>DB 연결 실패·권한 오류는 줄 하나의 문제가 아니라서 멈추고 던진다
 * </ul>
 */
public final class WithdrawalPurgeJob {

  /** 한 번 실행의 수. 값(ID 등)은 담지 않는다. */
  public record Summary(
      int processed, int kept, int failed, int remaining, int dueSoon, int overdue) {}

  static final UUID FIRST = new UUID(0L, 0L);

  private final JdbcTemplate jdbc;
  private final TransactionOperations perTarget;
  private final Clock clock;
  private final int pageSize;

  /**
   * @param perTarget 줄마다 감쌀 트랜잭션. 운영은 줄마다 새 트랜잭션, 시험은 세이브포인트
   */
  public WithdrawalPurgeJob(
      JdbcTemplate jdbc, TransactionOperations perTarget, Clock clock, int pageSize) {
    this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    this.perTarget = Objects.requireNonNull(perTarget, "perTarget");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.pageSize = pageSize;
  }

  private record Target(UUID id, UUID room, String kind, UUID targetId, Instant withdrawnAt) {}

  public Summary run() {
    int processed = 0;
    int kept = 0;
    int failed = 0;
    int overdue = 0;
    UUID after = FIRST;
    while (true) {
      List<Target> page = pending(after);
      for (Target target : page) {
        Instant now = clock.instant();
        try {
          String outcome = perTarget.execute(status -> purge(target, now));
          processed++;
          if (outcome != null && outcome.startsWith("KEPT_")) {
            kept++;
          }
          if (WithdrawalPurgeDeadline.overdue(target.withdrawnAt(), now)) {
            overdue++;
          }
        } catch (DataAccessException e) {
          if (fatal(e)) {
            throw e;
          }
          failed++;
        }
      }
      if (page.size() < pageSize) {
        break;
      }
      after = page.getLast().id();
    }
    Instant now = clock.instant();
    List<Instant> left =
        jdbc.query(
            "SELECT withdrawn_at FROM state.withdrawal_purge_target WHERE status = 'PENDING'",
            (rs, i) -> rs.getTimestamp(1).toInstant());
    int dueSoon = 0;
    for (Instant withdrawnAt : left) {
      if (WithdrawalPurgeDeadline.overdue(withdrawnAt, now)) {
        overdue++;
      } else if (WithdrawalPurgeDeadline.dueSoon(withdrawnAt, now)) {
        dueSoon++;
      }
    }
    return new Summary(processed, kept, failed, left.size(), dueSoon, overdue);
  }

  private List<Target> pending(UUID after) {
    return jdbc.query(
        """
        SELECT id, room_record_id, target_kind, target_id, withdrawn_at
        FROM state.withdrawal_purge_target
        WHERE status = 'PENDING' AND id > ?
        ORDER BY id
        LIMIT ?
        """,
        (rs, i) ->
            new Target(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getObject(4, UUID.class),
                rs.getTimestamp(5).toInstant()),
        after,
        pageSize);
  }

  /** 호실 잠금은 함수 안에서 먼저 잡고 목록 줄은 그 뒤에 바꾼다(탈퇴가 호실을 잠그고 목록에 넣는 순서와 같은 방향). */
  private String purge(Target target, Instant now) {
    Timestamp at = Timestamp.from(now);
    String outcome =
        target.kind().equals("ROOM_RECORD")
            ? jdbc.queryForObject(
                "SELECT state.purge_withdrawn_room(?, ?)", String.class, target.room(), at)
            : jdbc.queryForObject(
                "SELECT state.purge_withdrawal_draft(?, ?, ?, ?)",
                String.class,
                target.room(),
                target.kind(),
                target.targetId(),
                at);
    jdbc.update(
        "UPDATE state.withdrawal_purge_target SET status = 'DONE', outcome = ?, done_at = ?"
            + " WHERE id = ? AND status = 'PENDING'",
        outcome,
        at,
        target.id());
    return outcome;
  }

  /** 연결 실패(08xxx)·권한 오류(42501)는 다른 줄도 똑같이 실패하므로 멈춘다. */
  static boolean fatal(Throwable e) {
    if (connectionFailure(e)) {
      return true;
    }
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof SQLException sql && "42501".equals(sql.getSQLState())) {
        return true;
      }
    }
    return false;
  }

  /** 연결 실패인지(타이머가 다시 시도할 수 있음). */
  static boolean connectionFailure(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof CannotGetJdbcConnectionException) {
        return true;
      }
      if (t instanceof SQLException sql
          && sql.getSQLState() != null
          && sql.getSQLState().startsWith("08")) {
        return true;
      }
    }
    return false;
  }
}
