package com.chilsuitjo.back.room.repository;

import com.chilsuitjo.back.global.common.TargetKind;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 탈퇴 삭제 대상 목록({@code state.withdrawal_purge_target}, V38, #775 1번)에 넣는다. 앱은 넣기만 하고, 읽고 상태를 바꾸는 것은
 * 삭제 작업({@code WithdrawalPurgeCommand})이다. 같은 (회원, 호실, 종류, 대상)이 이미 있으면 그대로 둔다(탈퇴 다시 시도).
 */
@Repository
@RequiredArgsConstructor
public class WithdrawalPurgeTargets {

  private final JdbcTemplate jdbc;

  public void add(
      UUID memberId, UUID roomRecordId, TargetKind kind, UUID targetId, Instant withdrawnAt) {
    insert(memberId, roomRecordId, kind.name(), targetId, withdrawnAt);
  }

  /**
   * 부분 삭제 ②의 대상 행동 하나({@code target_kind = 'ACTION'}, V43, #775 4번). 행동은 행동 기록 대상 종류({@link
   * TargetKind})가 아니라 따로 둔다.
   */
  public void addAction(UUID memberId, UUID roomRecordId, UUID actionId, Instant withdrawnAt) {
    insert(memberId, roomRecordId, "ACTION", actionId, withdrawnAt);
  }

  private void insert(
      UUID memberId, UUID roomRecordId, String kind, UUID targetId, Instant withdrawnAt) {
    Timestamp at = Timestamp.from(withdrawnAt);
    jdbc.update(
        """
        INSERT INTO state.withdrawal_purge_target
          (id, member_id, room_record_id, target_kind, target_id, withdrawn_at, created_at)
        VALUES (uuidv7(), ?, ?, ?, ?, ?, ?)
        ON CONFLICT DO NOTHING
        """,
        memberId,
        roomRecordId,
        kind,
        targetId,
        at,
        at);
  }
}
