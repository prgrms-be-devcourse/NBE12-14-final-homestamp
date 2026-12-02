package com.chilsuitjo.back.room.dto;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 자동 마감 작업자가 볼 호실 하나(KEEP-2, #537). 거주 종료이고 정산 완료 전인 호실과 그 자동 마감 기한이다.
 *
 * @param roomRecordId 호실 기록
 * @param dueAt 자동 마감 기한({@code room_record.autoclose_due_at}, 거주 종료 때 정함)
 */
public record AutocloseDue(UUID roomRecordId, Instant dueAt) {

  public AutocloseDue {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(dueAt, "dueAt");
  }
}
