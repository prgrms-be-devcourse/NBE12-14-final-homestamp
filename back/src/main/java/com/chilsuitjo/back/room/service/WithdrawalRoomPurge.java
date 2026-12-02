package com.chilsuitjo.back.room.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 탈퇴로 통째 지울 호실 하나를 지운다(06 KEEP-4a 혼자 쓴 호실, 03 6-4 "양쪽 다 탈퇴", #775 2번). 실제 일은 DB 함수 {@code
 * state.purge_withdrawn_room}(V37)이 한다: 호실 행부터 잠그고 자격을 다시 본 뒤 삭제 감사·아웃박스를 남기고 {@code
 * purge_room_record}를 부른다(런북 「호출 트랜잭션」 1~4 순서). 삭제 작업 역할에는 표 권한을 더하지 않고 이 함수 EXECUTE만 준다.
 *
 * <p>스프링 빈이 아니라 아무도 부르지 않는다. 부르는 쪽(삭제 작업 명령, #775 Q2)과 무엇을 부를지(대상 목록, #775 Q1)는 아직 정하지 않았다. 운영에서
 * 실제로 지우는 것은 운영 연결(#775 7번) 뒤다. 부르는 쪽이 한 트랜잭션으로 감싼다.
 */
public final class WithdrawalRoomPurge {

  /** 결과. 이름은 DB 함수가 돌려주는 값과 같다. */
  public enum Outcome {
    /** 지웠다. */
    DELETED,
    /** 호실이 없다(이미 지움). 다시 불러도 같다. */
    NOT_FOUND,
    /** 연결됨·공유 중단 자리가 있어 지우지 않았다. */
    KEPT_OCCUPIED,
    /** 탈퇴한 자리가 없어 지우지 않았다. */
    KEPT_NOT_WITHDRAWN,
    /** 다른 호실이 이 호실로 합류해 지우지 않았다(합류 전 기록 먼저 지우기는 이번 범위 밖). */
    KEPT_JOINED
  }

  private final JdbcTemplate jdbc;

  public WithdrawalRoomPurge(JdbcTemplate jdbc) {
    this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
  }

  /**
   * @param roomRecordId 지울 호실
   * @param at 삭제 기록·아웃박스 시각
   */
  public Outcome purge(UUID roomRecordId, Instant at) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(at, "at");
    String outcome =
        jdbc.queryForObject(
            "SELECT state.purge_withdrawn_room(?, ?)",
            String.class,
            roomRecordId,
            Timestamp.from(at));
    return Outcome.valueOf(outcome);
  }
}
