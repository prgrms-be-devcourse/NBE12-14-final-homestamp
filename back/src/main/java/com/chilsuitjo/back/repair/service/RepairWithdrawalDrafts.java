package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.repair.entity.RepairCase;
import com.chilsuitjo.back.repair.repository.RepairCaseRepository;
import com.chilsuitjo.back.room.service.WithdrawalDrafts;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 탈퇴하는 측이 등록했고 보인 적 없는 수리 건({@link WithdrawalDrafts}, #775). */
@Service
@RequiredArgsConstructor
public class RepairWithdrawalDrafts implements WithdrawalDrafts {

  private final RepairCaseRepository cases;

  @Override
  public TargetKind kind() {
    return TargetKind.REPAIR_CASE;
  }

  @Override
  public List<UUID> draftsOf(UUID roomRecordId, PartySide withdrawerSide) {
    return cases
        .findByRoomRecordIdAndCreatedBySideAndFirstShownAtIsNull(roomRecordId, withdrawerSide)
        .stream()
        .map(RepairCase::getId)
        .toList();
  }
}
