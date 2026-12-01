package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.room.dto.EditRoomInfoRequest;
import com.chilsuitjo.back.room.repository.RegionRepository;
import com.chilsuitjo.back.room.repository.RoomInfoStateStore;
import com.chilsuitjo.back.room.rule.RoomInfoTransitions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 호실 정보 고치기(06 ROOM-1c·1d, 4-3 {@code POST /api/rooms/{id}/info}, #752). 트랜잭션은 pipeline이 연다(09
 * 3-1). 그래서 여기에 {@code @Transactional}을 두지 않는다.
 *
 * <p>오류: 남의 호실 {@code NOT_FOUND}, 정산 완료·합류 전 기록·내가 공유를 그만둔 호실이면 pipeline 거절, 거주 중이 아니거나 만든 측이 아니거나
 * 이미 처음 알렸거나(초대) 내 쪽을 바꾸려 하면 {@code INVALID_STATE}(내 쪽 바꾸기는 #752 협의 뒤), 코드표에 없거나 고를 수 없는 법정동·모두 지금과
 * 같은 값은 {@code VALIDATION_FAILED}.
 */
@Service
@RequiredArgsConstructor
public class RoomInfoService {

  private final ActionPipeline pipeline;
  private final RoomInfoStateStore store;
  private final RoomInfoTransitions rules;
  private final RegionRepository regions;

  /**
   * 고치고 행동 {@code EDIT_ROOM_INFO}를 남긴다. payload에는 고친 뒤 값({@value RoomInfoTransitions#AFTER})과 고치기 전
   * 값({@value RoomInfoTransitions#BEFORE})이 남는다.
   *
   * @return 같은 키로 이미 남긴 요청이라 새로 남기지 않았으면 true
   */
  public boolean edit(
      UUID roomRecordId, UUID memberId, String idempotencyKey, EditRoomInfoRequest request) {
    if (!regions.existsByCodeAndActiveTrue(request.regionCode())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    Map<String, Object> after = new LinkedHashMap<>();
    after.put(RoomInfoTransitions.SIDE, request.side().name());
    after.put(RoomInfoTransitions.REGION_CODE, request.regionCode());
    after.put(RoomInfoTransitions.ALIAS, request.alias());
    ActionCommand command =
        new ActionCommand(
            roomRecordId,
            Actor.member(memberId),
            ActionType.EDIT_ROOM_INFO,
            idempotencyKey,
            null,
            null,
            null,
            null,
            Map.of(RoomInfoTransitions.AFTER, after));
    return pipeline.execute(command, store, rules).action().replayed();
  }
}
