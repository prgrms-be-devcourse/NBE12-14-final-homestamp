package com.chilsuitjo.back.inspection.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.repository.InspectionSight;
import com.chilsuitjo.back.room.service.ShownOnWithdrawal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 때 점검의 공개 시각 채우기({@link ShownOnWithdrawal}, #580). 상대가 공유를 그만둔 동안 탈퇴하는 측이 보낸 점검은 그때 {@code
 * markShown}이 불리지 않아({@code InspectionStateStore}의 확인 요청 저장) {@code first_shown_at}이 비어 있다. 고르는 기준은
 * 상세 조회와 같은 {@link InspectionSight#shownAfterWithdrawal}이다: 작성 중 점검과, 탈퇴자 자신이 그만둔 시각에 작성 중이던 점검은
 * 채우지 않아 탈퇴 삭제 ①로 지워진다(05 2-10 "초안").
 */
@Service
@RequiredArgsConstructor
public class InspectionShownOnWithdrawal implements ShownOnWithdrawal {

  private final InspectionRepository inspections;
  private final InspectionSight sight;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markShownOnWithdrawal(
      UUID roomRecordId, PartySide withdrawerSide, Instant withdrawerStoppedAt, Instant at) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    Objects.requireNonNull(at, "at");
    inspections
        .findByRoomRecordIdAndAuthorSideAndFirstShownAtIsNull(roomRecordId, withdrawerSide)
        .stream()
        .filter(row -> sight.shownAfterWithdrawal(row, withdrawerStoppedAt))
        .forEach(row -> row.markShown(at));
  }
}
