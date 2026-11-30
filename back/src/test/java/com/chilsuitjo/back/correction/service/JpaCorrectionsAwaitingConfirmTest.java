package com.chilsuitjo.back.correction.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.correction.entity.CorrectionRequest;
import com.chilsuitjo.back.correction.repository.CorrectionRequestRepository;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.correction.rule.CorrectionTargetKind;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.CorrectionAwaitingConfirm;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RoomPhase;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 다시 공유할 때 고친 내용 확인 요청을 열 기록 고르기(#314 선행 계약 2번, {@code CorrectionsAwaitingConfirm}). 어느 기록을 어느 측으로
 * 주는지만 본다. 요청 이력·호실 단계는 부르는 쪽(D) 몫이라 여기서 보지 않는다.
 */
class JpaCorrectionsAwaitingConfirmTest {

  private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");

  private final CorrectionRequestRepository corrections = mock(CorrectionRequestRepository.class);
  private final CounterpartReader parties = mock(CounterpartReader.class);
  private final JpaCorrectionsAwaitingConfirm port =
      new JpaCorrectionsAwaitingConfirm(corrections, parties);
  private final UUID room = UUID.randomUUID();

  @Test
  void 기다리는_고친_내용이_남은_기록마다_고친_측의_요청_하나다() {
    UUID repairCase = UUID.randomUUID();
    UUID payment = UUID.randomUUID();
    // 같은 수리 건의 두 칸을 고쳐도 요청은 기록당 하나다(05 2-4). 순서는 기록의 첫 고친 내용 순서
    waiting(
        correction(CorrectionTargetKind.REPAIR_CASE, repairCase, PartySide.TENANT),
        correction(CorrectionTargetKind.PAYMENT, payment, PartySide.LANDLORD),
        correction(CorrectionTargetKind.REPAIR_CASE, repairCase, PartySide.TENANT));
    open(PartySide.TENANT);
    open(PartySide.LANDLORD);

    assertThat(port.of(room))
        .containsExactly(
            awaiting(TargetKind.REPAIR_CASE, repairCase, PartySide.TENANT),
            awaiting(TargetKind.PAYMENT, payment, PartySide.LANDLORD));
  }

  @Test
  void 입주일을_고쳤으면_대상은_호실_기록이다() {
    waiting(correction(CorrectionTargetKind.MOVE_IN_DATE, room, PartySide.TENANT));
    open(PartySide.TENANT);

    assertThat(port.of(room))
        .containsExactly(
            new CorrectionAwaitingConfirm(RequestTarget.roomRecord(room), PartySide.TENANT));
  }

  @Test
  void 점검_항목과_송금도_그_기록이_대상이다() {
    UUID item = UUID.randomUUID();
    UUID transfer = UUID.randomUUID();
    waiting(
        correction(CorrectionTargetKind.INSPECTION_ITEM, item, PartySide.LANDLORD),
        correction(CorrectionTargetKind.SETTLEMENT_TRANSFER, transfer, PartySide.LANDLORD));
    open(PartySide.LANDLORD);

    assertThat(port.of(room))
        .containsExactly(
            awaiting(TargetKind.INSPECTION_ITEM, item, PartySide.LANDLORD),
            awaiting(TargetKind.SETTLEMENT_TRANSFER, transfer, PartySide.LANDLORD));
  }

  @Test
  void 한_기록을_두_측이_고쳤으면_숨기지_않고_실패한다() {
    // 한 기록은 원래 기록한 측만 고친다(05 2-4). 섞였으면 기록이 깨진 것이다
    UUID repairCase = UUID.randomUUID();
    waiting(
        correction(CorrectionTargetKind.REPAIR_CASE, repairCase, PartySide.TENANT),
        correction(CorrectionTargetKind.REPAIR_CASE, repairCase, PartySide.LANDLORD));

    assertThatThrownBy(() -> port.of(room)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 공유_중단_제한이_살아_있으면_주지_않는다() {
    UUID mine = UUID.randomUUID();
    UUID theirs = UUID.randomUUID();
    waiting(
        correction(CorrectionTargetKind.REPAIR_CASE, mine, PartySide.TENANT),
        correction(CorrectionTargetKind.REPAIR_CASE, theirs, PartySide.LANDLORD));
    when(parties.read(room, PartySide.TENANT))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, NOW), facts(PartyPresence.CONNECTED, null)));
    when(parties.read(room, PartySide.LANDLORD))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, null), facts(PartyPresence.CONNECTED, NOW)));

    // 내 제한이든 상대 제한이든 살아 있으면 묻지 않는다(불변식 18)
    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 상대_자리가_탈퇴면_주지_않는다() {
    waiting(correction(CorrectionTargetKind.REPAIR_CASE, UUID.randomUUID(), PartySide.TENANT));
    when(parties.read(room, PartySide.TENANT))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, null), facts(PartyPresence.WITHDRAWN, NOW)));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 자리는_측마다_한_번만_읽는다() {
    waiting(
        correction(CorrectionTargetKind.REPAIR_CASE, UUID.randomUUID(), PartySide.TENANT),
        correction(CorrectionTargetKind.PAYMENT, UUID.randomUUID(), PartySide.TENANT));
    open(PartySide.TENANT);

    assertThat(port.of(room)).hasSize(2);
    verify(parties, times(1)).read(room, PartySide.TENANT);
  }

  @Test
  void 기다리는_고친_내용이_없으면_빈_목록이고_호실이_없으면_거절한다() {
    waiting();

    assertThat(port.of(room)).isEmpty();
    assertThatThrownBy(() -> port.of(null)).isInstanceOf(NullPointerException.class);
  }

  private void waiting(CorrectionRequest... rows) {
    when(corrections.findByRoomRecordIdAndStatusOrderByCreatedAtAscIdAsc(
            room, CorrectionStatus.WAITING))
        .thenReturn(List.of(rows));
  }

  /** 이 측이 물을 수 있는 호실(상대 연결됨, 공유 중단 없음). */
  private void open(PartySide side) {
    when(parties.read(room, side))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, null), facts(PartyPresence.CONNECTED, null)));
  }

  private static RoomParties rooms(PartyFacts mine, PartyFacts counterpart) {
    return new RoomParties(RoomPhase.LIVING, mine, counterpart);
  }

  private static PartyFacts facts(PartyPresence presence, Instant sharingStoppedAt) {
    return new PartyFacts(null, null, presence, sharingStoppedAt, false, false, null);
  }

  private static CorrectionAwaitingConfirm awaiting(TargetKind kind, UUID id, PartySide side) {
    return new CorrectionAwaitingConfirm(RequestTarget.of(kind, id), side);
  }

  private static CorrectionRequest correction(
      CorrectionTargetKind kind, UUID targetId, PartySide requestedBy) {
    CorrectionRequest row = mock(CorrectionRequest.class);
    when(row.targetKind()).thenReturn(kind);
    when(row.targetId()).thenReturn(targetId);
    when(row.getRequestedBySide()).thenReturn(requestedBy);
    return row;
  }
}
