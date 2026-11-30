package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.notification.entity.SmsSendHoldRow;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 전체 신규 문자 보류({@code state.sms_send_hold}). 줄은 넣고 풀기만 하고 지우지 않는다. */
public interface SmsSendHoldRepository extends Repository<SmsSendHoldRow, UUID> {

  @Query(
      value = "SELECT EXISTS (SELECT 1 FROM state.sms_send_hold WHERE released_at IS NULL)",
      nativeQuery = true)
  boolean existsActive();

  /** {@code from}~{@code to}와 겹친 보류 시간의 합(마이크로초). 풀리지 않은 보류는 {@code to}까지로 센다. */
  @Query(
      value =
          """
          SELECT COALESCE(CAST(sum(EXTRACT(EPOCH FROM
                   LEAST(COALESCE(released_at, :to), :to) - GREATEST(started_at, :from))) * 1000000 AS bigint), 0)
          FROM state.sms_send_hold
          WHERE started_at < :to AND COALESCE(released_at, :to) > :from
          """,
      nativeQuery = true)
  long heldMicrosBetween(@Param("from") Instant from, @Param("to") Instant to);

  /** 풀리지 않은 보류가 없을 때만 넣는다. 넣었으면 1, 이미 있으면 0이다(동시에 넣어도 한 줄, 유일 색인). */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          INSERT INTO state.sms_send_hold (id, reason, started_at)
          VALUES (pg_catalog.uuidv7(), :reason, :at)
          ON CONFLICT ((released_at IS NULL)) WHERE released_at IS NULL DO NOTHING
          """,
      nativeQuery = true)
  int startIfNoneActive(@Param("reason") String reason, @Param("at") Instant at);

  /** {@code before} 전에 시작한 풀리지 않은 보류를 {@code at}에 푼다. 그 뒤에 시작한 보류는 그대로다. 푼 수를 돌려준다. */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          UPDATE state.sms_send_hold SET released_at = :at
          WHERE released_at IS NULL AND started_at < :before AND started_at <= :at
          """,
      nativeQuery = true)
  int releaseStartedBefore(@Param("before") Instant before, @Param("at") Instant at);
}
