package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.DeletionAuditEntry;
import com.chilsuitjo.back.notification.rule.OutboxKind;
import com.chilsuitjo.back.notification.rule.OutboxStatus;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 삭제 기록을 운영 버킷에 옮겨 쓸 줄({@code outbox} AUDIT_WRITE, #775 8번, 04 8장, 05 2-9). 줄은 삭제와 같은 트랜잭션에서 생긴다(탈퇴
 * 확인 기록 함수, 수신 거부 해제 {@code SmsOptOutRepository}, 삭제 작업). payload는 {@code {"deletionLogId"}}뿐이고 키는
 * {@code audit:<기록 ID>}다. 줄을 꺼내 실제로 쓰는 것은 {@link AuditWriteWorker}다.
 *
 * <p>상태: 대기({@code PENDING}) → 쓰는 중({@code SENDING}, {@link #claim}을 커밋한 뒤 파일을 씀) → 끝남({@code
 * DONE}, S3가 새로 만들었다고 답한 뒤에만). 쓰기가 실패하면 대기로 되돌려 다시 시도한다({@link #retryLater}). 포기하지 않는다. 쓰는 중에 앱이
 * 멈추면 가져간 지 {@code app.outbox.recovery.stale-after}가 지난 뒤 다시 꺼낸다.
 *
 * <p>{@code FAILED}는 이 종류에서 <b>같은 키의 파일이 이미 있어(412) 운영 확인을 기다림</b> 하나만 뜻한다({@link #markExists}). 앞선
 * 시도의 쓰기가 성공했는데 결과를 적지 못한 경우일 수도, 다른 내용이 있는 경우일 수도 있어 끝남으로 바꾸지 않는다. 운영자가 객체를 확인하기 전에는 이 줄을 지우거나 끝내지
 * 않는다.
 *
 * <p>기록 내용은 표를 직접 읽지 않고 DB 함수 {@code log.deletion_audit_entry}로 읽는다(앱 역할은 {@code log.deletion_log}에
 * INSERT만). 함수는 이 줄이 쓰는 중일 때만 그 줄의 기록 한 줄을 준다.
 */
@Service
public class AuditWriteOutbox {

  private final OutboxRepository outbox;
  private final JdbcTemplate jdbc;
  private final Duration staleAfter;

  AuditWriteOutbox(
      OutboxRepository outbox,
      JdbcTemplate jdbc,
      @Value("${app.outbox.recovery.stale-after:10m}") Duration staleAfter) {
    if (staleAfter == null || staleAfter.compareTo(Duration.ofMinutes(1)) < 0) {
      throw new IllegalArgumentException("app.outbox.recovery.stale-after는 1분 이상이어야 해요");
    }
    this.outbox = outbox;
    this.jdbc = jdbc;
    this.staleAfter = staleAfter;
  }

  /**
   * 꺼낸 한 줄.
   *
   * @param writeId 줄 ID
   * @param at 꺼낼 때의 다음 시도 시각(가져간 뒤에는 가져간 시각). 끝냄·다시 시도는 이 값이 그대로일 때만 적는다
   * @param attempts 가져간 횟수(가져간 뒤에는 이번 시도 포함)
   */
  public record DueWrite(UUID writeId, Instant at, int attempts) {}

  /** 가져간 줄과 그 줄의 기록. 함수가 기록을 주지 않았으면(줄과 기록이 맞지 않음) 기록이 비어 있다. */
  public record Claimed(DueWrite due, Optional<DeletionAuditEntry> entry) {}

  /**
   * 시각이 된 대기 줄과 오래된 쓰는 중 줄을 {@code limit}개까지 잠가 꺼낸다({@code SKIP LOCKED}). 같은 트랜잭션에서 {@link #claim}을
   * 부른다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<DueWrite> lockDue(Instant now, int limit) {
    Objects.requireNonNull(now, "now");
    if (limit < 1) {
      throw new IllegalArgumentException("limit은 1 이상이어야 해요");
    }
    return outbox.lockDueAuditWrites(now, now.minus(staleAfter), limit).stream()
        .map(o -> new DueWrite(o.getId(), o.getNextAttemptAt(), o.getAttempts()))
        .toList();
  }

  /**
   * 쓰는 중으로 적고, 같은 트랜잭션에서 그 줄의 기록을 함수로 읽는다. {@link #lockDue}와 같은 트랜잭션에서 부르고, 커밋한 <b>뒤에</b> 파일을 쓴다. 그
   * 사이 줄이 바뀌었으면 비어 있다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Claimed> claim(DueWrite due, Instant takenAt) {
    // DB는 마이크로초까지 둔다. 자르지 않으면 다시 읽은 값과 같지 않아 끝냄이 늘 거짓이다
    Instant at = Objects.requireNonNull(takenAt, "takenAt").truncatedTo(ChronoUnit.MICROS);
    Optional<Outbox> row = locked(due, OutboxStatus.PENDING, OutboxStatus.SENDING);
    if (row.isEmpty()) {
      return Optional.empty();
    }
    Outbox o = row.get();
    o.markSending(at);
    // 함수는 줄이 SENDING일 때만 기록을 준다. 바꾼 상태를 먼저 보낸다
    outbox.flush();
    DueWrite claimed = new DueWrite(o.getId(), at, o.getAttempts());
    return Optional.of(new Claimed(claimed, entry(o.getId())));
  }

  /** S3가 새로 만들었다. 다른 작업자가 다시 가져갔거나 줄이 바뀌었으면 거짓이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean markDone(DueWrite claimed) {
    Optional<Outbox> row = locked(claimed, OutboxStatus.SENDING);
    row.ifPresent(Outbox::markDone);
    return row.isPresent();
  }

  /** 같은 키의 파일이 이미 있다(412). 운영 확인을 기다리는 실패로 둔다. 줄이 바뀌었으면 거짓이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean markExists(DueWrite claimed) {
    Optional<Outbox> row = locked(claimed, OutboxStatus.SENDING);
    row.ifPresent(Outbox::markFailed);
    return row.isPresent();
  }

  /** 쓰기가 실패했다. 대기로 되돌려 {@code nextAttemptAt}에 다시 꺼내게 한다. 줄이 바뀌었으면 거짓이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean retryLater(DueWrite claimed, Instant nextAttemptAt) {
    Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");
    Optional<Outbox> row = locked(claimed, OutboxStatus.SENDING);
    row.ifPresent(o -> o.retryAt(nextAttemptAt.truncatedTo(ChronoUnit.MICROS)));
    return row.isPresent();
  }

  /** 아직 끝나지 않은(대기·쓰는 중) 줄 가운데 {@code createdBefore} 전에 생긴 수. */
  @Transactional(readOnly = true)
  public long countOverdue(Instant createdBefore) {
    return outbox.countOpenAuditWritesCreatedBefore(Objects.requireNonNull(createdBefore));
  }

  /** 같은 키의 파일이 있어 운영 확인을 기다리는 줄 수. */
  @Transactional(readOnly = true)
  public long countExists() {
    return outbox.countFailedAuditWrites();
  }

  /** 아직 끝나지 않은 줄 가운데 가장 오래된 줄이 생긴 시각. 없으면 비어 있다. */
  @Transactional(readOnly = true)
  public Optional<Instant> oldestOpenCreatedAt() {
    Timestamp oldest =
        jdbc.queryForObject(
            "SELECT min(created_at) FROM state.outbox"
                + " WHERE kind = 'AUDIT_WRITE' AND status IN ('PENDING', 'SENDING')",
            Timestamp.class);
    return Optional.ofNullable(oldest).map(Timestamp::toInstant);
  }

  private Optional<DeletionAuditEntry> entry(UUID writeId) {
    List<DeletionAuditEntry> rows =
        jdbc.query(
            "SELECT id, target_kind, target_id, reason, phone_hmac, chain_room_id, room_seq,"
                + " prev_hash, action_hash, created_at FROM log.deletion_audit_entry(?)",
            (rs, i) ->
                new DeletionAuditEntry(
                    rs.getObject("id", UUID.class),
                    rs.getString("target_kind"),
                    rs.getObject("target_id", UUID.class),
                    rs.getString("reason"),
                    rs.getString("phone_hmac"),
                    rs.getObject("chain_room_id", UUID.class),
                    rs.getObject("room_seq", Long.class),
                    rs.getBytes("prev_hash"),
                    rs.getBytes("action_hash"),
                    rs.getTimestamp("created_at").toInstant()),
            writeId);
    return rows.stream().findFirst();
  }

  private Optional<Outbox> locked(DueWrite due, OutboxStatus... statuses) {
    Objects.requireNonNull(due, "due");
    List<OutboxStatus> allowed = List.of(statuses);
    return outbox
        .lockById(due.writeId())
        .filter(o -> o.getKind() == OutboxKind.AUDIT_WRITE)
        .filter(o -> allowed.contains(o.getStatus()))
        .filter(o -> o.getNextAttemptAt().equals(due.at()));
  }
}
