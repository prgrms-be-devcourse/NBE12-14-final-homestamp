package com.chilsuitjo.back.repair.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RepairAwaitingConfirm;
import com.chilsuitjo.back.notification.dto.RepairAwaitingReshare;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RoomPhase;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.repair.entity.RepairCase;
import com.chilsuitjo.back.repair.repository.RepairCaseRepository;
import com.chilsuitjo.back.repair.rule.ClosedBy;
import com.chilsuitjo.back.repair.rule.RepairStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 초대 때(#562, #370 SV-05, {@code RepairsAwaitingConfirm})와 다시 공유 때(#700, {@code
 * RepairsAwaitingReshare}) 확인 요청을 열 수리 건 고르기. 어느 건을 어느 종류로 주는지만 본다. 초대와 이어 실제 요청이 열리는 것은 {@code
 * RepairInviteRequestApiTest}가 DB로 본다.
 */
class JpaRepairsAwaitingConfirmTest {

  private final RepairCaseRepository cases = mock(RepairCaseRepository.class);
  private final CounterpartReader parties = mock(CounterpartReader.class);
  private final ActionReader actions = mock(ActionReader.class);
  private final JpaRepairsAwaitingConfirm port =
      new JpaRepairsAwaitingConfirm(cases, parties, actions);
  private final UUID room = UUID.randomUUID();

  @Test
  void 시작_전_처리_중이고_하자_인정에_답이_없으면_등록한_측의_하자_확인이다() {
    RepairCase notStarted = repair(PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.PENDING);
    RepairCase inProgress =
        repair(PartySide.TENANT, RepairStatus.IN_PROGRESS, AckState.UNCONFIRMED);
    inRoom(notStarted, inProgress);
    open(PartySide.TENANT);

    assertThat(port.of(room))
        .containsExactly(
            defect(notStarted, PartySide.TENANT), defect(inProgress, PartySide.TENANT));
    // 종료 확인 대기 건이 없으면 행동을 읽지 않는다
    verify(actions, never()).findByTargets(any(), any());
  }

  @Test
  void 종료_확인_대기_건은_마지막으로_종료를_요청한_측의_종료_확인_하나만이다() {
    // 하자 인정에 답이 없어도 하자 확인은 주지 않는다(#314 선행 계약 2번 B 답, 다시 공유 때 쓰는 조건)
    RepairCase closeWait = repair(PartySide.TENANT, RepairStatus.CLOSE_WAIT, AckState.PENDING);
    inRoom(closeWait);
    // stub 도중에 다른 mock을 부르면 Mockito가 거절해서 행동 목록과 대상을 먼저 만든다
    List<ActionTarget> targets = List.of(ActionTarget.repairCase(closeWait.getId()));
    List<ActionEntry> history =
        List.of(
            action(closeWait, ActionType.REQUEST_CLOSE, PartySide.TENANT),
            action(closeWait, ActionType.NOT_YET, PartySide.LANDLORD),
            action(closeWait, ActionType.REQUEST_CLOSE, PartySide.LANDLORD));
    when(actions.findByTargets(room, targets)).thenReturn(history);
    open(PartySide.LANDLORD);

    assertThat(port.of(room))
        .containsExactly(
            new RepairAwaitingConfirm(
                closeWait.getId(), RequestKind.CLOSE_CONFIRM, PartySide.LANDLORD));
  }

  @Test
  void 종료_확인_대기인데_종료_요청_행동이_없으면_숨기지_않고_실패한다() {
    RepairCase closeWait = repair(PartySide.TENANT, RepairStatus.CLOSE_WAIT, AckState.PENDING);
    inRoom(closeWait);
    when(actions.findByTargets(any(), any())).thenReturn(List.of());

    assertThatThrownBy(() -> port.of(room)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 하자_인정에_이미_답했으면_주지_않는다() {
    inRoom(
        repair(PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.ACK),
        repair(PartySide.TENANT, RepairStatus.IN_PROGRESS, AckState.NEED_MORE),
        repair(PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.DISPUTE));
    open(PartySide.TENANT);

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 혼자_끝낸_처리_완료_건은_끝낸_측의_종료_확인_하나만이다() {
    // 하자 인정에 답이 없어도 하자 확인은 주지 않는다: 끝난 건에 열어도 여는 것이 없다(SV-05)
    RepairCase byTenant = done(PartySide.TENANT, ClosedBy.TENANT);
    RepairCase byLandlord = done(PartySide.TENANT, ClosedBy.LANDLORD);
    inRoom(byTenant, byLandlord);
    open(PartySide.TENANT);
    open(PartySide.LANDLORD);

    assertThat(port.of(room))
        .containsExactly(
            new RepairAwaitingConfirm(
                byTenant.getId(), RequestKind.CLOSE_CONFIRM, PartySide.TENANT),
            new RepairAwaitingConfirm(
                byLandlord.getId(), RequestKind.CLOSE_CONFIRM, PartySide.LANDLORD));
  }

  @Test
  void 양측이_확인한_처리_완료_건은_주지_않는다() {
    inRoom(done(PartySide.TENANT, ClosedBy.BOTH));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 공유_중단_제한이_살아_있는_측의_건은_주지_않는다() {
    RepairCase mine = repair(PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.PENDING);
    RepairCase theirs = repair(PartySide.LANDLORD, RepairStatus.NOT_STARTED, AckState.PENDING);
    inRoom(mine, theirs);
    when(parties.read(room, PartySide.TENANT))
        .thenReturn(rooms(facts(PartyPresence.CONNECTED, NOW), facts(PartyPresence.INVITED, null)));
    when(parties.read(room, PartySide.LANDLORD))
        .thenReturn(rooms(facts(PartyPresence.INVITED, null), facts(PartyPresence.CONNECTED, NOW)));

    // 내 제한이든 상대 제한이든 살아 있으면 묻지 않는다(불변식 18)
    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 상대_자리가_탈퇴면_주지_않는다() {
    // 탈퇴한 자리는 다시 초대할 수 없지만, 상대 탈퇴로 혼자 끝낸 건은 기록 상태로 가를 수 없어 막아 둔다
    inRoom(done(PartySide.TENANT, ClosedBy.TENANT));
    when(parties.read(room, PartySide.TENANT))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, null), facts(PartyPresence.WITHDRAWN, NOW)));

    assertThat(port.of(room)).isEmpty();
  }

  @Test
  void 자리는_측마다_한_번만_읽는다() {
    inRoom(
        repair(PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.PENDING),
        repair(PartySide.TENANT, RepairStatus.IN_PROGRESS, AckState.PENDING));
    open(PartySide.TENANT);

    assertThat(port.of(room)).hasSize(2);
    verify(parties, times(1)).read(room, PartySide.TENANT);
  }

  @Test
  void 수리_건이_없으면_빈_목록이고_호실이_없으면_거절한다() {
    inRoom();

    assertThat(port.of(room)).isEmpty();
    assertThatThrownBy(() -> port.of(null)).isInstanceOf(NullPointerException.class);
  }

  // ---- 다시 공유(#700, RepairsAwaitingReshare) ----

  /** 세입자가 공유를 그만둔 시각. 그 전 사실에는 요청이 있었고 이 시각에 SHARING_STOPPED로 닫혔다. */
  private static final Instant STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  @Test
  void 다시_공유_중단_동안_그만둔_사람이_등록한_새_하자는_등록_시각과_함께_나온다() {
    RepairCase during =
        repair(
            PartySide.TENANT,
            RepairStatus.NOT_STARTED,
            AckState.PENDING,
            STOPPED.plusSeconds(3600));
    inRoom(during);
    open(PartySide.TENANT);

    List<RepairAwaitingReshare> result = port.ofResharing(room);

    assertThat(result)
        .containsExactly(
            new RepairAwaitingReshare(
                during.getId(),
                RequestKind.DEFECT_CONFIRM,
                PartySide.TENANT,
                STOPPED.plusSeconds(3600)));
    // 그 건에 하자 확인 요청이 한 번도 없었으니 부르는 쪽이 연다
    assertThat(opens(result.getFirst(), null)).isTrue();
  }

  @Test
  void 다시_공유_중단_동안_남은_사람이_낸_종료_요청은_그_요청_시각과_함께_나온다() {
    RepairCase closeWait =
        repair(
            PartySide.TENANT, RepairStatus.CLOSE_WAIT, AckState.ACK, STOPPED.minusSeconds(86400));
    inRoom(closeWait);
    // 중단 전 종료 요청은 이미 답했고(아직이에요), 중단 동안 집주인이 다시 종료를 요청했다
    Instant firstAsk = STOPPED.minusSeconds(7200);
    Instant answered = STOPPED.minusSeconds(3600);
    Instant secondAsk = STOPPED.plusSeconds(3600);
    List<ActionTarget> targets = List.of(ActionTarget.repairCase(closeWait.getId()));
    List<ActionEntry> history =
        List.of(
            action(closeWait, ActionType.REQUEST_CLOSE, PartySide.LANDLORD, firstAsk),
            action(closeWait, ActionType.NOT_YET, PartySide.TENANT, answered),
            action(closeWait, ActionType.REQUEST_CLOSE, PartySide.LANDLORD, secondAsk));
    when(actions.findByTargets(room, targets)).thenReturn(history);
    open(PartySide.LANDLORD);

    List<RepairAwaitingReshare> result = port.ofResharing(room);

    assertThat(result)
        .containsExactly(
            new RepairAwaitingReshare(
                closeWait.getId(), RequestKind.CLOSE_CONFIRM, PartySide.LANDLORD, secondAsk));
    // 같은 종류의 마지막 요청(첫 종료 요청)은 답으로 닫혔고, 이 종료 요청은 그 뒤라 새 판이다
    assertThat(opens(result.getFirst(), answered)).isTrue();
  }

  @Test
  void 다시_공유_중단_전에_요청이_있던_기록은_사실_시각이_닫힌_요청보다_앞서_열리지_않는다() {
    // 둘 다 중단 전에 생겨 요청이 열렸고, 공유 중단(SHARING_STOPPED)으로 STOPPED에 닫혔다
    RepairCase defect =
        repair(
            PartySide.LANDLORD,
            RepairStatus.IN_PROGRESS,
            AckState.PENDING,
            STOPPED.minusSeconds(86400));
    RepairCase closeWait =
        repair(
            PartySide.TENANT, RepairStatus.CLOSE_WAIT, AckState.ACK, STOPPED.minusSeconds(86400));
    inRoom(defect, closeWait);
    List<ActionTarget> targets = List.of(ActionTarget.repairCase(closeWait.getId()));
    List<ActionEntry> history =
        List.of(
            action(
                closeWait, ActionType.REQUEST_CLOSE, PartySide.TENANT, STOPPED.minusSeconds(60)));
    when(actions.findByTargets(room, targets)).thenReturn(history);
    open(PartySide.TENANT);
    open(PartySide.LANDLORD);

    List<RepairAwaitingReshare> result = port.ofResharing(room);

    // 기록 상태로는 둘 다 기다리는 상태라 나오지만, 사실이 닫힌 요청 전에 생겨 부르는 쪽이 되살리지 않는다
    assertThat(result).hasSize(2);
    assertThat(result).noneMatch(c -> opens(c, STOPPED));
  }

  @Test
  void 다시_공유_때_처리_완료_건은_혼자_끝냈어도_주지_않는다() {
    // 혼자 끝내기는 물을 상대가 처음부터 없을 때만 되므로 공유 중단 동안 생기지 않는다. 그런 건은 초대 때 연다
    inRoom(done(PartySide.TENANT, ClosedBy.TENANT), done(PartySide.TENANT, ClosedBy.BOTH));
    open(PartySide.TENANT);

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 다시_공유_때_하자_인정에_이미_답했으면_주지_않는다() {
    inRoom(
        repair(PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.ACK, STOPPED.plusSeconds(1)));
    open(PartySide.TENANT);

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 다시_공유했어도_상대의_공유_중단_제한이_남아_있으면_주지_않는다() {
    // 둘 다 그만뒀다가 세입자만 다시 공유했다(CONS-3f). 집주인이 다시 공유할 때 나온다
    inRoom(
        repair(
            PartySide.TENANT, RepairStatus.NOT_STARTED, AckState.PENDING, STOPPED.plusSeconds(1)));
    when(parties.read(room, PartySide.TENANT))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, null), facts(PartyPresence.CONNECTED, STOPPED)));

    assertThat(port.ofResharing(room)).isEmpty();
  }

  @Test
  void 다시_공유_때_종료_요청_행동이_없으면_숨기지_않고_실패하고_호실이_없으면_거절한다() {
    RepairCase closeWait = repair(PartySide.TENANT, RepairStatus.CLOSE_WAIT, AckState.ACK, STOPPED);
    inRoom(closeWait);
    when(actions.findByTargets(any(), any())).thenReturn(List.of());

    assertThatThrownBy(() -> port.ofResharing(room)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> port.ofResharing(null)).isInstanceOf(NullPointerException.class);
  }

  /**
   * 부르는 쪽이 지킬 계약({@link RepairAwaitingReshare#factAt()}): 그 건·종류에 요청이 없었거나, 사실이 마지막 요청이 닫힌 뒤에 생겼을
   * 때만 연다. 포트가 준 시각이 이 판정을 바르게 가르는지 본다.
   */
  private static boolean opens(RepairAwaitingReshare c, Instant lastRequestClosedAt) {
    return lastRequestClosedAt == null || c.factAt().isAfter(lastRequestClosedAt);
  }

  private static RepairCase repair(
      PartySide createdBy, RepairStatus status, AckState ack, Instant createdAt) {
    RepairCase row = repair(createdBy, status, ack);
    when(row.getCreatedAt()).thenReturn(createdAt);
    return row;
  }

  private static ActionEntry action(RepairCase row, ActionType type, PartySide side, Instant at) {
    ActionEntry entry = action(row, type, side);
    when(entry.createdAt()).thenReturn(at);
    return entry;
  }

  private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");

  private void inRoom(RepairCase... rows) {
    when(cases.findByRoomRecordIdOrderByCreatedAtAscIdAsc(room)).thenReturn(List.of(rows));
  }

  /** 이 측이 물을 수 있는 호실(상대 초대됨, 공유 중단 없음). */
  private void open(PartySide side) {
    when(parties.read(room, side))
        .thenReturn(
            rooms(facts(PartyPresence.CONNECTED, null), facts(PartyPresence.INVITED, null)));
  }

  private static RoomParties rooms(PartyFacts mine, PartyFacts counterpart) {
    return new RoomParties(RoomPhase.LIVING, mine, counterpart);
  }

  private static PartyFacts facts(PartyPresence presence, Instant sharingStoppedAt) {
    return new PartyFacts(null, null, presence, sharingStoppedAt, false, false, null);
  }

  private static RepairAwaitingConfirm defect(RepairCase row, PartySide side) {
    return new RepairAwaitingConfirm(row.getId(), RequestKind.DEFECT_CONFIRM, side);
  }

  private static RepairCase repair(PartySide createdBy, RepairStatus status, AckState ack) {
    RepairCase row = mock(RepairCase.class);
    when(row.getId()).thenReturn(UUID.randomUUID());
    when(row.getCreatedBySide()).thenReturn(createdBy);
    when(row.getStatus()).thenReturn(status);
    when(row.getDefectAck()).thenReturn(ack);
    return row;
  }

  private static ActionEntry action(RepairCase row, ActionType type, PartySide side) {
    ActionTarget target = ActionTarget.repairCase(row.getId());
    ActionEntry entry = mock(ActionEntry.class);
    when(entry.type()).thenReturn(type);
    when(entry.actorSide()).thenReturn(side);
    when(entry.target()).thenReturn(target);
    return entry;
  }

  private static RepairCase done(PartySide createdBy, ClosedBy closedBy) {
    RepairCase row = repair(createdBy, RepairStatus.DONE, AckState.PENDING);
    when(row.getClosedBy()).thenReturn(closedBy);
    return row;
  }
}
