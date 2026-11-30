package com.chilsuitjo.back.respond.dto;

import com.chilsuitjo.back.repair.dto.StaleRepairCase;
import com.chilsuitjo.back.repair.rule.StaleReason;
import java.time.Instant;
import java.util.UUID;

/**
 * 홈 "오래 멈춘 건" 한 줄(06 4-2 {@code stale}, REP-6a·6e, #369). 값은 수리 목록과 같은 계산이다({@code
 * RepairListService.stale}, #370 B-2).
 */
public record HomeStale(
    UUID roomRecordId,
    UUID repairCaseId,
    int no,
    String title,
    String partName,
    StaleReason reason,
    Instant lastActionAt) {

  public static HomeStale of(UUID roomRecordId, StaleRepairCase line) {
    return new HomeStale(
        roomRecordId,
        line.repairCaseId(),
        line.no(),
        line.title(),
        line.partName(),
        line.reason(),
        line.lastActionAt());
  }
}
