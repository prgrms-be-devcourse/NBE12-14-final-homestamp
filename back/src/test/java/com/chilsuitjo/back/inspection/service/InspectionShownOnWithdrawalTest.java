package com.chilsuitjo.back.inspection.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.repository.InspectionSight;
import com.chilsuitjo.back.inspection.rule.InspectionKind;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 탈퇴 때 점검 공개 시각 채우기(#580). 어느 점검을 고를지는 {@link InspectionSight#shownAfterWithdrawal}이 정하고(그 판단은
 * {@code InspectionSightWithdrawalTest}), 여기서는 고른 것만 채우는지 본다.
 */
class InspectionShownOnWithdrawalTest {

  private static final Instant CREATED = Instant.parse("2026-11-20T00:00:00Z");
  private static final Instant STOPPED = Instant.parse("2026-11-25T00:00:00Z");
  private static final Instant WITHDRAWN = Instant.parse("2026-11-30T00:00:00Z");

  private final InspectionRepository inspections = mock(InspectionRepository.class);
  private final InspectionSight sight = mock(InspectionSight.class);
  private final InspectionShownOnWithdrawal port =
      new InspectionShownOnWithdrawal(inspections, sight);
  private final UUID room = UUID.randomUUID();

  @Test
  void 탈퇴_뒤_보이게_되는_점검만_탈퇴_시각으로_채운다() {
    Inspection shown = inspection();
    Inspection hidden = inspection();
    unshown(PartySide.TENANT, shown, hidden);
    when(sight.shownAfterWithdrawal(shown, STOPPED)).thenReturn(true);
    when(sight.shownAfterWithdrawal(hidden, STOPPED)).thenReturn(false);

    port.markShownOnWithdrawal(room, PartySide.TENANT, STOPPED, WITHDRAWN);

    assertThat(shown.getFirstShownAt()).isEqualTo(WITHDRAWN);
    assertThat(hidden.getFirstShownAt()).isNull();
  }

  @Test
  void 탈퇴하는_측이_쓴_점검만_읽는다() {
    unshown(PartySide.LANDLORD);
    Inspection theirs = inspection();
    unshown(PartySide.TENANT, theirs);
    when(sight.shownAfterWithdrawal(theirs, null)).thenReturn(true);

    port.markShownOnWithdrawal(room, PartySide.LANDLORD, null, WITHDRAWN);

    assertThat(theirs.getFirstShownAt()).isNull();
  }

  private void unshown(PartySide author, Inspection... rows) {
    when(inspections.findByRoomRecordIdAndAuthorSideAndFirstShownAtIsNull(room, author))
        .thenReturn(List.of(rows));
  }

  private Inspection inspection() {
    Inspection row = new Inspection(room, InspectionKind.MOVE_IN, PartySide.TENANT, false, CREATED);
    row.changeStatus(InspectionStatus.REQUESTED);
    return row;
  }
}
