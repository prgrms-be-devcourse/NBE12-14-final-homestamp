package com.chilsuitjo.back.room.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.rule.RoomInfoState;
import com.chilsuitjo.back.room.rule.RoomInfoTransitions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 호실 정보 고치기({@code EDIT_ROOM_INFO}, 06 ROOM-1c)의 호실 정보를 읽고 쓴다({@code StateStore}, 09 2장). 규칙은 검사하지
 * 않는다(규칙은 {@link RoomInfoTransitions}에만).
 *
 * <p>{@code load}는 pipeline이 호실을 잠근 뒤에 불리므로 여기서 읽은 자리 상태는 최신이다(09 3-1 "계약"). {@code save}는 주소·별칭을
 * 바꾸고 고치기 전 값을 payload {@value RoomInfoTransitions#BEFORE}로 돌려준다. 이미 남은 행동 기록은 건드리지 않는다.
 */
@Component
@RequiredArgsConstructor
public class RoomInfoStateStore implements StateStore<RoomInfoState> {

  private final RoomRecordRepository rooms;
  private final PartyRepository parties;

  @Override
  public RoomInfoState load(ActionCommand command) {
    return read(command.roomRecordId(), command.actor().side());
  }

  /**
   * 이 측이 본 호실 정보. {@link #load}와 같은 값이고, 호실 상세의 {@code availableActions}도 이것으로 계산한다. 잠그지 않고 읽으므로
   * 상태를 바꾸는 판단에는 쓰지 않는다.
   */
  public RoomInfoState read(UUID roomRecordId, PartySide side) {
    RoomRecord room = room(roomRecordId);
    PartySide counterpartSide =
        room.getCreatedBySide() == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
    Party counterpart =
        parties
            .findByRoomRecordIdAndSide(roomRecordId, counterpartSide)
            .orElseThrow(() -> new IllegalStateException("반대쪽 자리가 없어요: " + roomRecordId));
    return new RoomInfoState(
        room.getStatus(),
        side,
        room.getCreatedBySide(),
        counterpart.getStatus(),
        room.getRegionCode(),
        room.getAlias());
  }

  @Override
  public SavedState save(ActionCommand command, RoomInfoState next) {
    RoomRecord room = room(command.roomRecordId());
    Map<String, Object> before = new LinkedHashMap<>();
    before.put(RoomInfoTransitions.SIDE, room.getCreatedBySide().name());
    before.put(RoomInfoTransitions.REGION_CODE, room.getRegionCode());
    before.put(RoomInfoTransitions.ALIAS, room.getAlias());
    room.editInfo(next.regionCode(), next.alias());
    return SavedState.unchanged().withPayload(RoomInfoTransitions.BEFORE, before);
  }

  private RoomRecord room(UUID roomRecordId) {
    return rooms
        .findById(roomRecordId)
        .orElseThrow(() -> new IllegalStateException("잠근 호실이 없어요: " + roomRecordId));
  }
}
