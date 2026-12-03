package com.chilsuitjo.back.action.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 행동 기록 읽기. 보이는 범위(불변식 18, 공유를 그만둔 뒤 상대 행동 빼기) 거르기는 부르는 쪽이 한다(action은 party를 모른다).
 *
 * <p>진짜 구현({@code JpaActionWriter})은 {@code @Transactional(MANDATORY)}라 트랜잭션 안에서만 부를 수 있다. 조회 서비스는
 * 읽기 트랜잭션({@code @Transactional(readOnly = true)}) 안에서 부른다.
 */
public interface ActionReader {

  /**
   * 한 대상의 행동, {@code room_seq} 순. 경과 보기(REP-11)와 재계산에 쓴다. {@code ActionTarget.roomRecord(id)}면 그
   * 호실에서 대상 칸 없이 남은 행동(호실 기록 자체가 대상: 이사함, 정산 끝내기 …)이다.
   */
  List<ActionEntry> findByTarget(ActionTarget target);

  /** 한 호실의 행동 전체, {@code room_seq} 순. */
  List<ActionEntry> findByRoom(UUID roomRecordId);

  /**
   * 이 호실에서 이 대상들 중 하나를 가리키는 행동, {@code room_seq} 순. 목록 한 쪽처럼 여러 대상의 행동이 필요할 때 대상마다 부르지 않고 한 번에
   * 읽는다(#289 리뷰). 호실 자체 대상({@code ActionTarget.roomRecord})은 받지 않는다({@link #findByTarget}). 대상이 없으면
   * 빈 목록.
   */
  List<ActionEntry> findByTargets(UUID roomRecordId, Collection<ActionTarget> targets);

  /**
   * {@link #findByTargets}를 여러 호실에서 한 번에 읽는다(홈처럼 호실 여러 개의 줄을 만들 때, #679). 호실 안에서는 {@code room_seq}
   * 순이고 호실끼리의 순서는 정하지 않는다. 호실이나 대상이 없으면 빈 목록.
   */
  default List<ActionEntry> findByTargetsIn(
      Collection<UUID> roomRecordIds, Collection<ActionTarget> targets) {
    return roomRecordIds.stream()
        .distinct()
        .flatMap(roomRecordId -> findByTargets(roomRecordId, targets).stream())
        .toList();
  }

  /**
   * 이 회원이 이 호실들에서 직접 남긴 이 종류의 행동, 호실 안 {@code room_seq} 순. 측이나 자리가 아니라 {@code actor_member_id}로
   * 고르므로 같은 측 자리에 있던 다른 회원의 행동과 서버 행동은 빠진다(설정 공유 내역, #747). 호실이나 종류가 없으면 빈 목록.
   */
  List<ActionEntry> findByMember(
      UUID memberId, Collection<UUID> roomRecordIds, Collection<ActionType> types);
}
