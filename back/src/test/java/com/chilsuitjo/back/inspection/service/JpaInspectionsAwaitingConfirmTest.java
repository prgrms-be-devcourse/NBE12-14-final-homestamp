package com.chilsuitjo.back.inspection.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.inspection.entity.Inspection;
import com.chilsuitjo.back.inspection.entity.InspectionItem;
import com.chilsuitjo.back.inspection.repository.InspectionItemRepository;
import com.chilsuitjo.back.inspection.repository.InspectionRepository;
import com.chilsuitjo.back.inspection.repository.InspectionStateStore;
import com.chilsuitjo.back.inspection.rule.InspectionStatus;
import com.chilsuitjo.back.inspection.rule.LockReason;
import com.chilsuitjo.back.notification.dto.AwaitingConfirm;
import com.chilsuitjo.back.notification.rule.SoloReason;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 상대의 확인을 기다리는 점검 읽기(#317, #459, {@code InspectionsAwaitingConfirm}). 어느 점검을 주는지만 본다. 초대 문자·요청과 잇는
 * 것은 {@code RoomInviteApiTest}·{@code InspectionSoloReinviteApiTest}가 실제 DB로 본다.
 */
class JpaInspectionsAwaitingConfirmTest {

  private static final List<InspectionStatus> READ =
      List.of(InspectionStatus.REQUESTED, InspectionStatus.LOCKED);

  private final InspectionRepository inspections = mock(InspectionRepository.class);
  private final InspectionItemRepository items = mock(InspectionItemRepository.class);
  private final ActionReader actions = mock(ActionReader.class);
  private final JpaInspectionsAwaitingConfirm port =
      new JpaInspectionsAwaitingConfirm(inspections, items, actions);
  private final UUID room = UUID.randomUUID();

  @Test
  void 확인_요청_상태_점검을_쓴_측을_기준_측으로_준다() {
    Inspection row = inspection(PartySide.LANDLORD, InspectionStatus.REQUESTED, null);
    rows(row);
    items(row, item(PartySide.LANDLORD, AckState.PENDING));

    assertThat(port.of(room)).containsExactly(new AwaitingConfirm(row.getId(), PartySide.LANDLORD));
  }

  @Test
  void 쓴_측_항목이_없으면_하자_기록_없음_확인을_기다려_준다() {
    Inspection row = requested(PartySide.TENANT);
    rows(row);
    items(row);

    assertThat(port.of(room)).containsExactly(new AwaitingConfirm(row.getId(), PartySide.TENANT));
  }

  @Test
  void 미확인_항목이_남아_있어도_준다() {
    Inspection row = requested(PartySide.TENANT);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.ACK), item(PartySide.TENANT, AckState.UNCONFIRMED));

    assertThat(port.of(room)).hasSize(1);
  }

  @Test
  void 쓴_측_항목에_모두_답했으면_주지_않는다() {
    // 주면 닫힌 요청 대신 새 확인 요청이 하나 더 열린다(포트 계약)
    Inspection row = requested(PartySide.TENANT);
    rows(row);
    items(
        row,
        item(PartySide.TENANT, AckState.ACK),
        item(PartySide.TENANT, AckState.DISPUTE),
        item(PartySide.LANDLORD, AckState.PENDING));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 확인_요청_상태도_잠김도_아니면_읽지_않는다() {
    rows();

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 호실이_없으면_거절한다() {
    assertThatThrownBy(() -> port.of(null)).isInstanceOf(NullPointerException.class);
  }

  // ---- 혼자 잠근 점검(#459) ----

  @Test
  void 상대_없음으로_혼자_잠근_점검에_답할_항목이_남았으면_준다() {
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.ACK), item(PartySide.TENANT, AckState.PENDING));
    history(row, soloLock(SoloReason.NO_COUNTERPART));

    assertThat(port.of(room)).containsExactly(new AwaitingConfirm(row.getId(), PartySide.TENANT));
  }

  @Test
  void 혼자_잠근_점검의_미확인_항목도_답할_항목이다() {
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.UNCONFIRMED));
    history(row, soloLock(SoloReason.NO_COUNTERPART));

    assertThat(port.of(room)).hasSize(1);
  }

  @Test
  void 혼자_잠근_점검에_이미_답을_받았으면_주지_않는다() {
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.ACK), item(PartySide.TENANT, AckState.NEED_MORE));
    history(row, soloLock(SoloReason.NO_COUNTERPART));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 항목_없이_혼자_잠근_점검은_하자_기록_없음_확인_전이면_준다() {
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row);
    history(row, soloLock(SoloReason.NO_COUNTERPART));

    assertThat(port.of(room)).hasSize(1);
  }

  @Test
  void 항목_없이_혼자_잠근_점검에_상대가_하자_기록_없음을_확인했으면_주지_않는다() {
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row);
    history(
        row,
        soloLock(SoloReason.NO_COUNTERPART),
        entry(ActionType.CONFIRM_ALL, PartySide.LANDLORD, Map.of()));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 탈퇴나_공유_중단으로_혼자_잠근_점검은_주지_않는다() {
    Inspection withdrawn = solo(PartySide.TENANT);
    Inspection stopped = solo(PartySide.TENANT);
    rows(withdrawn, stopped);
    items(withdrawn, item(PartySide.TENANT, AckState.PENDING));
    items(stopped, item(PartySide.TENANT, AckState.PENDING));
    history(withdrawn, soloLock(SoloReason.COUNTERPART_WITHDRAWN));
    history(stopped, soloLock(SoloReason.SHARING_STOPPED));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 모르는_혼자_진행_이유면_주지_않는다() {
    // INVITE_REJECTED는 D의 SoloReason 값이 들어온 뒤 연결한다(#436)
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.PENDING));
    history(
        row,
        entry(ActionType.LOCK, PartySide.TENANT, Map.of(InspectionStateStore.SOLO_REASON, "X")));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 항목_응답으로_잠긴_점검은_주지_않는다() {
    Inspection row = inspection(PartySide.TENANT, InspectionStatus.LOCKED, LockReason.ALL_RESOLVED);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.UNCONFIRMED));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 혼자_잠그기_행동이_없는_SOLO_점검은_거절한다() {
    Inspection row = solo(PartySide.TENANT);
    rows(row);
    items(row, item(PartySide.TENANT, AckState.PENDING));
    history(row, entry(ActionType.LOCK, null, Map.of()));

    assertThatThrownBy(() -> port.of(room)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 확인_요청_상태와_혼자_잠근_점검을_만든_순서대로_준다() {
    Inspection moveIn = solo(PartySide.TENANT);
    Inspection moveOut = requested(PartySide.LANDLORD);
    rows(moveIn, moveOut);
    items(moveIn, item(PartySide.TENANT, AckState.PENDING));
    items(moveOut);
    history(moveIn, soloLock(SoloReason.NO_COUNTERPART));

    assertThat(port.of(room))
        .containsExactly(
            new AwaitingConfirm(moveIn.getId(), PartySide.TENANT),
            new AwaitingConfirm(moveOut.getId(), PartySide.LANDLORD));
  }

  private void rows(Inspection... rows) {
    when(inspections.findByRoomRecordIdAndStatusInOrderByCreatedAtAsc(room, READ))
        .thenReturn(List.of(rows));
  }

  private void items(Inspection row, InspectionItem... rows) {
    when(items.findByInspectionIdOrderByIdAsc(row.getId())).thenReturn(List.of(rows));
  }

  private void history(Inspection row, ActionEntry... entries) {
    when(actions.findByTarget(ActionTarget.inspection(row.getId()))).thenReturn(List.of(entries));
  }

  private static Inspection requested(PartySide author) {
    return inspection(author, InspectionStatus.REQUESTED, null);
  }

  private static Inspection solo(PartySide author) {
    return inspection(author, InspectionStatus.LOCKED, LockReason.SOLO);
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

  private static InspectionItem item(PartySide addedBy, AckState status) {
    InspectionItem row = mock(InspectionItem.class);
    when(row.getAddedBySide()).thenReturn(addedBy);
    when(row.getStatus()).thenReturn(status);
    return row;
  }

  private static ActionEntry soloLock(SoloReason reason) {
    return entry(
        ActionType.LOCK,
        PartySide.TENANT,
        Map.of("lockReason", "SOLO", InspectionStateStore.SOLO_REASON, reason.name()));
  }

  private static ActionEntry entry(ActionType type, PartySide side, Map<String, Object> payload) {
    ActionEntry entry = mock(ActionEntry.class);
    when(entry.type()).thenReturn(type);
    when(entry.actorSide()).thenReturn(side);
    when(entry.payload()).thenReturn(payload);
    when(entry.createdAt()).thenReturn(Instant.EPOCH);
    return entry;
  }
}
