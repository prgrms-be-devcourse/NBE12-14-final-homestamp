package com.chilsuitjo.back.inspection.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.rule.InspectionKind;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 탈퇴 때 점검 공개 시각 채우기(#580, decisions 2026-11-30 {@code first_shown_at} 줄). 어느 점검을 채우는지만 본다. */
class InspectionShownOnWithdrawalTest {

  private static final Instant CREATED = Instant.parse("2026-11-20T00:00:00Z");
  private static final Instant WITHDRAWN = Instant.parse("2026-11-30T00:00:00Z");

  private final InspectionRepository inspections = mock(InspectionRepository.class);
  private final InspectionShownOnWithdrawal port = new InspectionShownOnWithdrawal(inspections);
  private final UUID room = UUID.randomUUID();

  @Test
  void 상대가_그만둔_동안_보낸_점검은_탈퇴_시각으로_채운다() {
    // 상대 중단 동안 보낸 점검은 공동 기록이다. 채우지 않으면 탈퇴 삭제 ①이 초안으로 지운다(05 2-10)
    Inspection requested = inspection(InspectionStatus.REQUESTED);
    Inspection locked = inspection(InspectionStatus.LOCKED);
    unshown(PartySide.TENANT, requested, locked);

    port.markShownOnWithdrawal(room, PartySide.TENANT, WITHDRAWN);

    assertThat(requested.getFirstShownAt()).isEqualTo(WITHDRAWN);
    assertThat(locked.getFirstShownAt()).isEqualTo(WITHDRAWN);
  }

  @Test
  void 작성_중_점검은_채우지_않아_초안으로_지워진다() {
    Inspection draft = inspection(InspectionStatus.DRAFT);
    unshown(PartySide.TENANT, draft);

    port.markShownOnWithdrawal(room, PartySide.TENANT, WITHDRAWN);

    assertThat(draft.getFirstShownAt()).isNull();
  }

  @Test
  void 탈퇴하는_측이_쓴_점검만_읽는다() {
    unshown(PartySide.LANDLORD);
    Inspection theirs = inspection(InspectionStatus.REQUESTED);
    unshown(PartySide.TENANT, theirs);

    port.markShownOnWithdrawal(room, PartySide.LANDLORD, WITHDRAWN);

    assertThat(theirs.getFirstShownAt()).isNull();
  }

  private void unshown(PartySide author, Inspection... rows) {
    when(inspections.findByRoomRecordIdAndAuthorSideAndFirstShownAtIsNull(room, author))
        .thenReturn(List.of(rows));
  }

  private Inspection inspection(InspectionStatus status) {
    Inspection row = new Inspection(room, InspectionKind.MOVE_IN, PartySide.TENANT, false, CREATED);
    row.changeStatus(status);
    return row;
  }
}
