package com.chilsuitjo.back.inspection.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.rule.InspectionItemTransitions;
import com.chilsuitjo.back.inspection.rule.InspectionKind;
import com.chilsuitjo.back.inspection.rule.InspectionState;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import com.chilsuitjo.back.inspection.rule.InspectionTransitions;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.WaitService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 탈퇴 뒤 남은 사람에게 점검이 보이게 되나({@link InspectionSight#shownAfterWithdrawal}, #580). 탈퇴 때 공개 시각 채우기와 탈퇴
 * 삭제 ①이 이 판단 하나로 갈린다. 시작 → 작성 중, 확인 요청 → 확인 요청으로 다시 계산하도록 전이 규칙을 둔다.
 */
class InspectionSightWithdrawalTest {

  private static final Instant STARTED = Instant.parse("2026-11-20T00:00:00Z");
  private static final Instant REQUESTED = Instant.parse("2026-11-22T00:00:00Z");

  private final InspectionTransitions rules = mock(InspectionTransitions.class);
  private final ActionReader actions = mock(ActionReader.class);
  private final InspectionSight sight =
      new InspectionSight(
          mock(CounterpartReader.class),
          actions,
          rules,
          new InspectionItemTransitions(Duration.ofDays(7)),
          mock(InspectionItemVersionRepository.class),
          mock(WaitService.class));

  private final UUID room = UUID.randomUUID();
  private final UUID inspectionId = UUID.randomUUID();
  private Inspection row;

  @BeforeEach
  void setUp() {
    row = new Inspection(room, InspectionKind.MOVE_IN, PartySide.TENANT, false, STARTED);
    ReflectionTestUtils.setField(row, "id", inspectionId);
    when(rules.initial()).thenReturn(InspectionState.NONE);
    when(rules.apply(any(), any()))
        .thenAnswer(call -> {
          ActionEntry action = call.getArgument(1);
          InspectionStatus next =
              action.type() == ActionType.START_INSPECTION
                  ? InspectionStatus.DRAFT
                  : InspectionStatus.REQUESTED;
          return new InspectionState(
              InspectionKind.MOVE_IN,
              next,
              PartySide.TENANT,
              STARTED,
              null,
              null,
              null,
              null,
              null,
              null,
              null);
        });
    when(actions.findByTarget(ActionTarget.inspection(inspectionId)))
        .thenReturn(
            List.of(
                entry(ActionType.START_INSPECTION, STARTED),
                entry(ActionType.REQUEST_INSPECTION_CONFIRM, REQUESTED)));
  }

  @Test
  void 작성_중_점검은_보이지_않는다() {
    assertThat(sight.shownAfterWithdrawal(row, null)).isFalse();
  }

  @Test
  void 탈퇴자가_그만두지_않았으면_보낸_점검은_보인다() {
    row.changeStatus(InspectionStatus.REQUESTED);

    assertThat(sight.shownAfterWithdrawal(row, null)).isTrue();
  }

  @Test
  void 탈퇴자가_그만두기_전에_보낸_점검은_보인다() {
    row.changeStatus(InspectionStatus.REQUESTED);

    assertThat(sight.shownAfterWithdrawal(row, REQUESTED)).isTrue();
  }

  @Test
  void 탈퇴자가_그만둘_때_작성_중이던_점검은_그_뒤_보냈어도_보이지_않는다() {
    // 상대가 "지금까지 쓴 것으로" 보낸 경우(06 INSP-1f)처럼 그만둔 뒤 보내져도 상대가 본 적이 없다(03 6-4 "작성 중 점검")
    row.changeStatus(InspectionStatus.REQUESTED);

    assertThat(sight.shownAfterWithdrawal(row, REQUESTED.minusSeconds(60))).isFalse();
  }

  @Test
  void 탈퇴자가_그만둔_뒤_시작한_점검은_보이지_않는다() {
    row.changeStatus(InspectionStatus.REQUESTED);

    assertThat(sight.shownAfterWithdrawal(row, STARTED.minusSeconds(60))).isFalse();
  }

  private ActionEntry entry(ActionType type, Instant at) {
    return new ActionEntry(
        UUID.randomUUID(),
        room,
        0,
        type,
        PartySide.TENANT,
        null,
        null,
        null,
        ActionTarget.inspection(inspectionId),
        null,
        null,
        null,
        null,
        at);
  }
}
