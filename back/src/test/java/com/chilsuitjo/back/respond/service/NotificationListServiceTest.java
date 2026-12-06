package com.chilsuitjo.back.respond.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.InAppNotificationView;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.InAppKind;
import com.chilsuitjo.back.notification.service.InAppNotificationService;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.payment.service.PaymentReader;
import com.chilsuitjo.back.repair.service.RepairListService;
import com.chilsuitjo.back.room.dto.MemberRoom;
import com.chilsuitjo.back.room.rule.RoomStatus;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 알림 목록의 상위 기록(#801). 실제 진행 기록·지불로 홈과 같은 값을 주는지는 {@code HomeApiTest}가 보고, 여기서는 상위 기록을 주지 않아야 하는 경우를
 * 본다: 공유 중단 제한, 내 호실이 아님, 대상이 지워짐, 계정 알림·다른 대상.
 */
class NotificationListServiceTest {

  private final InAppNotificationService notifications = mock(InAppNotificationService.class);
  private final RoomQueryService roomQuery = mock(RoomQueryService.class);
  private final RepairListService repairs = mock(RepairListService.class);
  private final PaymentReader payments = mock(PaymentReader.class);
  private final WaitQuery waits = mock(WaitQuery.class);
  private final NotificationListService service =
      new NotificationListService(
          notifications, roomQuery, new RequestParents(repairs, payments), waits);

  private final UUID me = UUID.randomUUID();
  private final UUID room = UUID.randomUUID();
  private final UUID caseId = UUID.randomUUID();

  @Test
  void 진행_기록과_지불_대상이면_상위_수리_건을_채우고_다른_칸은_그대로다() {
    UUID note = UUID.randomUUID();
    UUID payment = UUID.randomUUID();
    InAppNotificationView noteLine = line(room, TargetKind.PROGRESS_NOTE, note);
    InAppNotificationView paymentLine = line(room, TargetKind.PAYMENT, payment);
    when(notifications.list(me)).thenReturn(List.of(noteLine, paymentLine));
    when(roomQuery.roomsOf(me)).thenReturn(List.of(myRoom(room, false)));
    when(repairs.repairCaseOfProgressNote(room, me, note)).thenReturn(Optional.of(caseId));
    when(payments.repairCaseOf(room, payment)).thenReturn(Optional.of(caseId));

    List<InAppNotificationView> lines = service.list(me);

    RequestTarget parent = RequestTarget.of(TargetKind.REPAIR_CASE, caseId);
    assertThat(lines).containsExactly(noteLine.withParent(parent), paymentLine.withParent(parent));
  }

  @Test
  void 대상이_지워졌으면_상위_기록은_없다() {
    UUID note = UUID.randomUUID();
    when(notifications.list(me)).thenReturn(List.of(line(room, TargetKind.PROGRESS_NOTE, note)));
    when(roomQuery.roomsOf(me)).thenReturn(List.of(myRoom(room, false)));
    when(repairs.repairCaseOfProgressNote(room, me, note)).thenReturn(Optional.empty());

    assertThat(service.list(me)).singleElement().extracting(InAppNotificationView::parent).isNull();
  }

  @Test
  void 공유_중단_제한이_살아_있는_호실은_찾지_않고_지금처럼_비워_둔다() {
    when(notifications.list(me))
        .thenReturn(List.of(line(room, TargetKind.PROGRESS_NOTE, UUID.randomUUID())));
    when(roomQuery.roomsOf(me)).thenReturn(List.of(myRoom(room, true)));

    assertThat(service.list(me)).singleElement().extracting(InAppNotificationView::parent).isNull();
    verifyNoInteractions(repairs, payments);
  }

  @Test
  void 지금_내가_당사자가_아닌_호실이면_찾지_않는다() {
    when(notifications.list(me))
        .thenReturn(List.of(line(room, TargetKind.PAYMENT, UUID.randomUUID())));
    when(roomQuery.roomsOf(me)).thenReturn(List.of());

    assertThat(service.list(me)).singleElement().extracting(InAppNotificationView::parent).isNull();
    verifyNoInteractions(repairs, payments);
  }

  @Test
  void 수리_건_대상과_계정_알림만_있으면_호실도_읽지_않는다() {
    InAppNotificationView repairLine = line(room, TargetKind.REPAIR_CASE, caseId);
    InAppNotificationView account =
        new InAppNotificationView(
            UUID.randomUUID(),
            InAppKind.SERVICE,
            "PASSWORD_CHANGED",
            null,
            null,
            null,
            Instant.EPOCH,
            false,
            null,
            null,
            null,
            null,
            null);
    when(notifications.list(me)).thenReturn(List.of(repairLine, account));

    assertThat(service.list(me)).containsExactly(repairLine, account);
    verify(roomQuery, never()).roomsOf(any());
    verifyNoInteractions(repairs, payments);
  }

  @Test
  void 거주_종료_안내에는_마감_예정일과_내_측의_닫힌_건수를_호실마다_한_번_세어_채운다() {
    Instant due = Instant.parse("2027-03-01T00:00:00Z");
    Instant ended = Instant.parse("2026-12-01T14:59:59.999Z");
    InAppNotificationView first = residenceEnded(room);
    InAppNotificationView second = residenceEnded(room);
    InAppNotificationView elsewhere = residenceEnded(UUID.randomUUID());
    when(notifications.list(me)).thenReturn(List.of(first, second, elsewhere));
    when(roomQuery.roomsOf(me))
        .thenReturn(
            List.of(
                new MemberRoom(
                    room, PartySide.TENANT, RoomStatus.ENDED, false, false, null, due, ended)));
    when(waits.closedByRoomEnd(room, PartySide.TENANT)).thenReturn(2);

    List<InAppNotificationView> lines = service.list(me);

    assertThat(lines.get(0).endedAt()).isEqualTo(ended);
    assertThat(lines.get(0).autocloseDueAt()).isEqualTo(due);
    assertThat(lines.get(0).closedRequestCount()).isEqualTo(2);
    assertThat(lines.get(1).closedRequestCount()).isEqualTo(2);
    // 지금 당사자가 아닌 호실은 비워 둔다
    assertThat(lines.get(2).autocloseDueAt()).isNull();
    assertThat(lines.get(2).closedRequestCount()).isNull();
    verify(waits, org.mockito.Mockito.times(1)).closedByRoomEnd(room, PartySide.TENANT);
    verifyNoInteractions(repairs, payments);
  }

  private static InAppNotificationView residenceEnded(UUID roomId) {
    return new InAppNotificationView(
        UUID.randomUUID(),
        InAppKind.SERVICE,
        "RESIDENCE_ENDED",
        roomId,
        null,
        null,
        Instant.EPOCH,
        false,
        null,
        null,
        null,
        null,
        null);
  }

  private static InAppNotificationView line(UUID roomId, TargetKind kind, UUID id) {
    return new InAppNotificationView(
        UUID.randomUUID(),
        InAppKind.RESPONSE,
        null,
        roomId,
        RequestTarget.of(kind, id),
        null,
        Instant.EPOCH,
        false,
        null,
        null,
        null,
        null,
        null);
  }

  private static MemberRoom myRoom(UUID roomId, boolean sharingStopped) {
    return new MemberRoom(
        roomId,
        PartySide.LANDLORD,
        RoomStatus.LIVING,
        false,
        sharingStopped,
        sharingStopped ? Instant.EPOCH : null,
        null,
        null);
  }
}
