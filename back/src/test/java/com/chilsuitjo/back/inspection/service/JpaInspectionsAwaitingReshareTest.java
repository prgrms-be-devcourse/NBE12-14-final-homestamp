package com.chilsuitjo.back.inspection.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.entity.InspectionItem;
import com.chilsuitjo.back.inspection.repository.InspectionItemRepository;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import com.chilsuitjo.back.inspection.rule.LockReason;
import com.chilsuitjo.back.notification.dto.InspectionAwaitingReshare;
import com.chilsuitjo.back.notification.dto.UnconfirmedPayload;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 다시 공유 때 확인 요청을 열 점검 방향 읽기(#737, {@code InspectionsAwaitingReshare}). 어느 방향을 어떤 사실 시각으로 주는지만 본다.
 * 요청 이력과 견줘 여는 것은 {@code JpaConnectionFollowUp}이 맡는다.
 */
class JpaInspectionsAwaitingReshareTest {

  private static final List<InspectionStatus> ALL = List.of(InspectionStatus.values());
  private static final Instant T1 = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant T2 = T1.plusSeconds(60);
  private static final Instant T3 = T1.plusSeconds(120);

  private final InspectionRepository inspections = mock(InspectionRepository.class);
  private final InspectionItemRepository items = mock(InspectionItemRepository.class);
  private final ActionReader actions = mock(ActionReader.class);
  private final JpaInspectionsAwaitingReshare port =
      new JpaInspectionsAwaitingReshare(inspections, items, actions);
  private final UUID room = UUID.randomUUID();

  @BeforeEach
  void noSupplements() {
    when(actions.findByTargets(eq(room), any())).thenReturn(List.of());
  }

  @Test
  void 상대_측이_더한_확인_기다림_항목은_상대_측_방향으로_준다() {
    // 초대 포트(InspectionsAwaitingConfirm)는 쓴 측 기준이라 이 방향을 주지 않는다
    Inspection row = inspection(PartySide.LANDLORD, InspectionStatus.REQUESTED, null);
    rows(row);
    items(
        row,
        item(PartySide.LANDLORD, AckState.ACK, T1),
        item(PartySide.TENANT, AckState.PENDING, T2));

    assertThat(port.ofResharing(room))
        .containsExactly(new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T2));
  }

  @Test
  void 잠긴_뒤_추가_항목은_잠긴_이유와_상관없이_준다() {
    Inspection resolved =
        inspection(PartySide.TENANT, InspectionStatus.LOCKED, LockReason.ALL_RESOLVED);
    Inspection solo = inspection(PartySide.TENANT, InspectionStatus.LOCKED, LockReason.SOLO);
    rows(resolved, solo);
    items(
        resolved,
        item(PartySide.TENANT, AckState.ACK, T1),
        item(PartySide.TENANT, AckState.PENDING, T2));
    items(solo, item(PartySide.LANDLORD, AckState.PENDING, T3));

    assertThat(port.ofResharing(room))
        .containsExactly(
            new InspectionAwaitingReshare(resolved.getId(), PartySide.TENANT, T2),
            new InspectionAwaitingReshare(solo.getId(), PartySide.LANDLORD, T3));
  }

  @Test
  void 두_측이_모두_기다리면_방향마다_하나씩_준다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(
        row,
        item(PartySide.TENANT, AckState.PENDING, T1),
        item(PartySide.LANDLORD, AckState.PENDING, T2));

    assertThat(port.ofResharing(room))
        .containsExactlyInAnyOrder(
            new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T1),
            new InspectionAwaitingReshare(row.getId(), PartySide.LANDLORD, T2));
  }

  @Test
  void 사실_시각은_그_방향의_확인_기다림_항목_가운데_가장_늦게_더한_시각이다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(
        row,
        item(PartySide.LANDLORD, AckState.PENDING, T3),
        item(PartySide.LANDLORD, AckState.PENDING, T1));

    assertThat(port.ofResharing(room))
        .containsExactly(new InspectionAwaitingReshare(row.getId(), PartySide.LANDLORD, T3));
  }

  @Test
  void 보충했으면_마지막_보충_시각을_사실_시각으로_본다() {
    // 상대가 공유를 그만둔 동안 보충하면 항목은 확인 기다림으로 돌아가고 요청은 열리지 않는다(03 H "잠기는 조건")
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    InspectionItem supplemented = item(PartySide.TENANT, AckState.PENDING, T1);
    items(row, supplemented);
    UUID itemId = supplemented.getId();
    List<ActionEntry> history =
        List.of(
            entry(ActionType.SUPPLEMENT_ITEM, itemId, T2),
            entry(ActionType.SUPPLEMENT_ITEM, itemId, T3),
            entry(ActionType.RESPOND_ITEM, itemId, T3.plusSeconds(60)));
    when(actions.findByTargets(eq(room), any())).thenReturn(history);

    assertThat(port.ofResharing(room))
        .containsExactly(new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T3));
  }

  @Test
  void 작성_중_점검의_쓴_측_항목은_주지_않고_상대_측_항목은_준다() {
    // 작성 중 쓴 측 항목은 확인 요청 때 함께 묻고, 상대 측 항목은 더한 때 요청이 열린다(03 H "빠뜨린 하자 더하기")
    Inspection row = inspection(PartySide.LANDLORD, InspectionStatus.DRAFT, null);
    rows(row);
    items(
        row,
        item(PartySide.LANDLORD, AckState.PENDING, T1),
        item(PartySide.TENANT, AckState.PENDING, T2));

    assertThat(port.ofResharing(room))
        .containsExactly(new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T2));
  }

  @Test
  void 답했거나_상대_미확인인_항목만_남은_방향은_주지_않는다() {
    // 상대 미확인은 요청을 받았던 항목이라 다시 공유로 되살리지 않는다
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.LOCKED, LockReason.ALL_RESOLVED);
    rows(row);
    items(
        row,
        item(PartySide.TENANT, AckState.ACK, T1),
        item(PartySide.TENANT, AckState.NEED_MORE, T1),
        item(PartySide.TENANT, AckState.DISPUTE, T1),
        item(PartySide.TENANT, AckState.UNCONFIRMED, T2));

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 상대_미확인_항목은_사실_시각에_넣지_않는다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(
        row,
        item(PartySide.TENANT, AckState.PENDING, T1),
        item(PartySide.TENANT, AckState.UNCONFIRMED, T3));

    assertThat(port.ofResharing(room))
        .containsExactly(new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T1));
  }

  // ---- 쓴 측 항목 없는 "하자 기록 없음" 확인(INSP-1c, #745 D 7303738566) ----

  @Test
  void 쓴_측_항목_없이_확인_요청_상태면_마지막_확인_요청_시각으로_쓴_측_방향을_준다() {
    // 상대가 그만둔 동안 보낸 [확인 요청]은 점검만 확인 요청 상태로 바꾸고 요청을 열지 않는다
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(row);
    history(
        row,
        action(ActionType.REQUEST_INSPECTION_CONFIRM, PartySide.TENANT, T1),
        action(ActionType.REQUEST_INSPECTION_CONFIRM, PartySide.TENANT, T2));

    assertThat(port.ofResharing(room))
        .containsExactly(new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T2));
  }

  @Test
  void 상대_측_항목만_있으면_하자_기록_없음_확인과_상대_측_방향을_함께_준다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(row, item(PartySide.LANDLORD, AckState.PENDING, T3));
    history(row, action(ActionType.REQUEST_INSPECTION_CONFIRM, PartySide.TENANT, T1));

    assertThat(port.ofResharing(room))
        .containsExactlyInAnyOrder(
            new InspectionAwaitingReshare(row.getId(), PartySide.TENANT, T1),
            new InspectionAwaitingReshare(row.getId(), PartySide.LANDLORD, T3));
  }

  @Test
  void 상대가_하자_기록_없음을_확인했으면_쓴_측_방향을_주지_않는다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(row);
    history(
        row,
        action(ActionType.REQUEST_INSPECTION_CONFIRM, PartySide.TENANT, T1),
        action(ActionType.CONFIRM_ALL, PartySide.LANDLORD, T2));

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 쓴_측_방향이_미확인으로_끝났으면_하자_기록_없음_확인을_주지_않는다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.REQUESTED, null);
    rows(row);
    items(row);
    ActionEntry unconfirmed = action(ActionType.MARK_UNCONFIRMED, null, T2);
    UnconfirmedPayload payload =
        new UnconfirmedPayload(UUID.randomUUID(), RequestKind.INSPECTION_CONFIRM, PartySide.TENANT);
    when(unconfirmed.payloadAs(UnconfirmedPayload.class)).thenReturn(payload);
    history(row, action(ActionType.REQUEST_INSPECTION_CONFIRM, PartySide.TENANT, T1), unconfirmed);

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 작성_중이거나_잠긴_점검은_항목이_없어도_하자_기록_없음_확인을_주지_않는다() {
    Inspection draft = inspection(PartySide.TENANT, InspectionStatus.DRAFT, null);
    Inspection locked = inspection(PartySide.TENANT, InspectionStatus.LOCKED, LockReason.NO_ITEMS);
    rows(draft, locked);
    items(draft);
    items(locked);

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 점검이_없으면_빈_목록이다() {
    rows();

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 호실이_없으면_거절한다() {
    assertThatThrownBy(() -> port.ofResharing(null)).isInstanceOf(NullPointerException.class);
  }

  private void rows(Inspection... rows) {
    when(inspections.findByRoomRecordIdAndStatusInOrderByCreatedAtAsc(room, ALL))
        .thenReturn(List.of(rows));
  }

  private void items(Inspection row, InspectionItem... rows) {
    when(items.findByInspectionIdOrderByIdAsc(row.getId())).thenReturn(List.of(rows));
  }

  private static Inspection inspection(
      PartySide author, InspectionStatus status, LockReason lockReason) {
    Inspection row = mock(Inspection.class);
    when(row.getId()).thenReturn(UUID.randomUUID());
    when(row.getAuthorSide()).thenReturn(author);
    when(row.getStatus()).thenReturn(status);
    when(row.getLockReason()).thenReturn(lockReason);
    return row;
  }

  private static InspectionItem item(PartySide addedBy, AckState status, Instant createdAt) {
    InspectionItem row = mock(InspectionItem.class);
    when(row.getId()).thenReturn(UUID.randomUUID());
    when(row.getAddedBySide()).thenReturn(addedBy);
    when(row.getStatus()).thenReturn(status);
    when(row.getCreatedAt()).thenReturn(createdAt);
    return row;
  }

  private void history(Inspection row, ActionEntry... entries) {
    when(actions.findByTarget(ActionTarget.inspection(row.getId()))).thenReturn(List.of(entries));
  }

  private static ActionEntry action(ActionType type, PartySide side, Instant at) {
    ActionEntry entry = mock(ActionEntry.class);
    when(entry.type()).thenReturn(type);
    when(entry.actorSide()).thenReturn(side);
    when(entry.createdAt()).thenReturn(at);
    return entry;
  }

  private static ActionEntry entry(ActionType type, UUID itemId, Instant at) {
    ActionEntry entry = mock(ActionEntry.class);
    when(entry.type()).thenReturn(type);
    when(entry.target()).thenReturn(ActionTarget.of(TargetKind.INSPECTION_ITEM, itemId));
    when(entry.createdAt()).thenReturn(at);
    return entry;
  }
}
