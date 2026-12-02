package com.chilsuitjo.back.inspection.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.room.service.WithdrawalDrafts;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 탈퇴하는 측이 만들었고 보인 적 없는 점검({@link WithdrawalDrafts}, #775). 작성 중 점검도 든다. */
@Service
@RequiredArgsConstructor
public class InspectionWithdrawalDrafts implements WithdrawalDrafts {

  private final InspectionRepository inspections;

  @Override
  public TargetKind kind() {
    return TargetKind.INSPECTION;
  }

  @Override
  public List<UUID> draftsOf(UUID roomRecordId, PartySide withdrawerSide) {
    return inspections
        .findByRoomRecordIdAndAuthorSideAndFirstShownAtIsNull(roomRecordId, withdrawerSide)
        .stream()
        .map(Inspection::getId)
        .toList();
  }
}
