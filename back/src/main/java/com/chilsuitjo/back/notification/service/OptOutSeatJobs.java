package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.InviteSeat;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수신 거부한 번호로 초대된 다른 호실 자리 하나를 비울 줄({@code outbox} {@code OPT_OUT_SEAT}, #754). 링크 그만 받기 트랜잭션이 찾은
 * 자리마다 {@link #enqueue}로 남기고(함께 커밋·함께 롤백), link의 작업자가 커밋 뒤 줄 하나 = 트랜잭션 하나 = 호실 하나로 꺼낸다.
 *
 * <p>외부 호출이 없어 {@code SENDING}을 두지 않는다: 작업자는 {@link #lockNextDue}로 줄을 잠근 같은 트랜잭션에서 자리를 비우고 {@link
 * #markDone}까지 한다. 중간에 멈추거나 실패하면 그 트랜잭션이 통째로 되돌아가 줄은 {@code PENDING}으로 남는다. payload는 링크·호실·자리 ID만
 * 둔다(번호·번호 HMAC 없음, 작업자가 링크의 {@code phone_hmac}을 다시 읽는다).
 */
@Service
public class OptOutSeatJobs {

  static final String KIND = "OPT_OUT_SEAT";

  private final JdbcTemplate jdbc;

  public OptOutSeatJobs(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** 꺼낸 줄. payload가 모양에 맞지 않으면 세 ID가 비어 있다({@link #valid}). */
  public record Job(UUID id, int attempts, UUID linkId, UUID roomRecordId, UUID partyId) {

    public boolean valid() {
      return linkId != null && roomRecordId != null && partyId != null;
    }
  }

  /**
   * 부르는 쪽 트랜잭션({@code MANDATORY})에 줄을 하나 넣는다. 같은 링크·자리는 한 줄이다({@code opt-out-seat:<링크>:<자리>}, 이미
   * 있으면 그대로).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void enqueue(UUID linkId, InviteSeat seat, Instant at) {
    Objects.requireNonNull(linkId, "linkId");
    Objects.requireNonNull(seat, "seat");
    Objects.requireNonNull(at, "at");
    jdbc.update(
        """
        INSERT INTO state.outbox
          (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
        VALUES (pg_catalog.uuidv7(), ?, ?,
                jsonb_build_object('linkId', ?::text, 'roomRecordId', ?::text, 'partyId', ?::text),
                'PENDING', 0, ?, ?, 0)
        ON CONFLICT (dedupe_key) DO NOTHING
        """,
        KIND,
        "opt-out-seat:" + linkId + ":" + seat.partyId(),
        linkId.toString(),
        seat.roomRecordId().toString(),
        seat.partyId().toString(),
        Timestamp.from(at),
        Timestamp.from(at));
  }

  /** 때가 된 줄 하나를 잠근다(부르는 쪽 트랜잭션, {@code SKIP LOCKED}라 작업자가 여럿이어도 겹치지 않음). */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Job> lockNextDue(Instant now) {
    return jdbc
        .query(
            """
            SELECT id, attempts, payload ->> 'linkId' AS link_id,
                   payload ->> 'roomRecordId' AS room_record_id, payload ->> 'partyId' AS party_id
              FROM state.outbox
             WHERE kind = ? AND status = 'PENDING' AND next_attempt_at <= ?
             ORDER BY next_attempt_at, id
             LIMIT 1
               FOR UPDATE SKIP LOCKED
            """,
            (rs, i) ->
                new Job(
                    rs.getObject("id", UUID.class),
                    rs.getInt("attempts"),
                    uuid(rs.getString("link_id")),
                    uuid(rs.getString("room_record_id")),
                    uuid(rs.getString("party_id"))),
            KIND,
            Timestamp.from(now))
        .stream()
        .findFirst();
  }

  /** 잠근 줄을 끝낸다(자리 비우기·알림과 같은 트랜잭션). */
  @Transactional(propagation = Propagation.MANDATORY)
  public void markDone(UUID id) {
    update("status = 'DONE', attempts = attempts + 1", id);
  }

  /** payload를 읽을 수 없는 줄. 다시 시도해도 같으므로 실패로 둔다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void markFailed(UUID id) {
    update("status = 'FAILED', attempts = attempts + 1", id);
  }

  /** 처리 트랜잭션이 실패해 되돌아간 뒤, 새 트랜잭션에서 다음 시도 시각을 미룬다. */
  @Transactional
  public void retryLater(UUID id, Instant at) {
    jdbc.update(
        "UPDATE state.outbox SET attempts = attempts + 1, next_attempt_at = ?, version = version + 1"
            + " WHERE id = ? AND kind = ? AND status = 'PENDING'",
        Timestamp.from(at),
        id,
        KIND);
  }

  private void update(String set, UUID id) {
    int changed =
        jdbc.update(
            "UPDATE state.outbox SET "
                + set
                + ", version = version + 1 WHERE id = ? AND kind = ? AND status = 'PENDING'",
            id,
            KIND);
    if (changed != 1) {
      throw new IllegalStateException("잠근 다른 호실 자리 비우기 줄이 그대로가 아니에요");
    }
  }

  private static UUID uuid(String text) {
    if (text == null) {
      return null;
    }
    try {
      UUID id = UUID.fromString(text);
      return id.toString().equals(text) ? id : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
