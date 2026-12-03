package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.room.dto.AutocloseDue;
import com.chilsuitjo.back.room.dto.MemberRoom;
import com.chilsuitjo.back.room.dto.RoomPartSummary;
import com.chilsuitjo.back.room.dto.WithdrawalImpact;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 다른 도메인이 호실 쪽 값을 읽는 창구(09 3장 "room ← 모두"). 권한 검사는 {@link RoomAccessService}가 맡는다. */
public interface RoomQueryService {

  /**
   * 이 호실 기록의 부위를 돌려준다. 없는 부위와 다른 호실의 부위는 모두 {@code NOT_FOUND}다(ROOM-2a: 남의 호실 부위는 있는지도 알 수 없다). 그래서
   * 권한 검사를 통과한 호실 ID를 넘기면, 요청 본문에 남의 부위 ID가 와도 막힌다. 숨긴 부위도 지난 기록이 가리키므로 돌려준다.
   */
  RoomPartSummary findPart(UUID roomRecordId, UUID roomPartId);

  /**
   * {@link #findPart}를 여러 부위에 한 번에(목록·링크처럼 항목마다 부르지 않으려고, #397 리뷰). 하나라도 없거나 다른 호실의 부위면 {@code
   * NOT_FOUND}다. 같은 ID가 여러 번 와도 된다. 비었으면 빈 Map.
   *
   * @return 부위 ID → 부위
   */
  Map<UUID, RoomPartSummary> findParts(UUID roomRecordId, Collection<UUID> roomPartIds);

  /**
   * 이 회원에게 보이는 부위 상태(새 기록을 받을지 판단할 때). 공유를 그만둔 뒤(어느 쪽이든, 상대가 탈퇴하지 않았을 때)에는 부위 목록({@code GET
   * /api/rooms/{id}/parts}, #180)과 같게 그 시각까지의 부위 행동과 이 회원 측의 행동으로 다시 계산한 상태다(03 6-6 9번, 불변식 18,
   * #183). 그래서 그 뒤 상대가 더한 부위는 {@code NOT_FOUND}이고, 상대가 바꾼 숨김은 드러나지 않는다. 없는 부위·다른 호실의 부위·당사자가 아닌 회원도
   * {@code NOT_FOUND}다. 공유 중단이 없으면 {@link #findPart}와 같다.
   */
  RoomPartSummary findPartAsSeenBy(UUID roomRecordId, UUID roomPartId, UUID memberId);

  /**
   * {@link #findPartAsSeenBy}를 여러 호실·부위에 한 번에(홈처럼 호실 여러 개의 수리 건 줄을 만들 때 호실·부위마다 부르지 않으려고, #679).
   * 부위마다 값은 {@link #findPartAsSeenBy}와 같고, 하나라도 그 값이 {@code NOT_FOUND}면 전체가 {@code NOT_FOUND}다.
   * 비었으면 빈 Map.
   *
   * @param partsByRoom 호실 → 그 호실의 부위 ID
   * @return 부위 ID → 부위
   */
  default Map<UUID, RoomPartSummary> findPartsAsSeenBy(
      UUID memberId, Map<UUID, ? extends Collection<UUID>> partsByRoom) {
    Map<UUID, RoomPartSummary> result = new HashMap<>();
    partsByRoom.forEach((roomRecordId, partIds) ->
        partIds.forEach(partId ->
            result.computeIfAbsent(partId, id -> findPartAsSeenBy(roomRecordId, id, memberId))));
    return result;
  }

  /**
   * 이 회원이 당사자인 호실 기록 전부(홈이 호실마다 읽을 범위, #369·#370 A-8). 내 호실 목록({@code GET /api/rooms})과 같은 호실을 같은
   * 순서(새것부터)로 주지만 커서·상한이 없다(A-8: 첫 쪽에 없는 호실의 요청이 빠지지 않게). 호실을 거르지 않는다: 정산 완료·합류 전 기록·거주 중 거르기는 부르는
   * 쪽이 한다. 당사자인 호실이 없으면 빈 목록이다.
   */
  List<MemberRoom> roomsOf(UUID memberId);

  /**
   * 이 회원이 탈퇴하면 영향받는 호실(탈퇴 전 안내, 06 KEEP-4e, #461). 탈퇴({@code RoomWithdrawalService})가 자리를 바꾸는 호실(내
   * 자리가 연결됨·공유 중단)과 같은 범위를 보고, 호실마다 {@code WithdrawalFate.of}로 한 칸에만 센다. 읽기만 하고 잠그지 않는다. 회원이 활동
   * 중인지는 부르는 쪽이 본다. 당사자인 호실이 없으면 모두 0이다.
   */
  WithdrawalImpact withdrawalImpact(UUID memberId);

  /**
   * 자동 마감 작업자(KEEP-2, #537)가 볼 호실: 거주 종료(정산 완료 전)이고 자동 마감 기한이 {@code until} 이하인 호실을 기한·호실 ID 순으로
   * {@code (afterDue, afterId)} 뒤부터 {@code limit}개. 잠그지 않는다: 작업자는 호실마다 잠근 뒤 {@link
   * #autocloseDueAt}으로 다시 본다. 공유 중단·당사자는 거르지 않는다(공유 중단 중에도 마감, KEEP-2a).
   */
  List<AutocloseDue> autocloseDue(Instant until, Instant afterDue, UUID afterId, int limit);

  /**
   * 이 호실이 거주 종료(정산 완료 전)면 자동 마감 기한, 아니면(거주 중·정산 완료·없는 호실) 빈 값. 호실 기록 행을 잠근 트랜잭션 안에서 불러, 같은 잠금 안에서는
   * 값이 바뀌지 않게 쓴다(작업자의 잠근 뒤 다시 보기, #537).
   */
  Optional<Instant> autocloseDueAt(UUID roomRecordId);
}
