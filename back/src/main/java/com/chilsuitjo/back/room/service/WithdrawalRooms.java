package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.RoomRecordRepository;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.WithdrawalFate;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탈퇴가 닿는 호실과 호실마다의 운명(03 6-4, 06 KEEP-4). 탈퇴 처리({@link RoomWithdrawalService})와 탈퇴 전 안내({@link
 * RoomQueryService#withdrawalImpact}, KEEP-4e)가 같은 범위·같은 판단을 쓰게 한 곳에 둔다(#461). 그래서 안내에서 센 호실과 탈퇴가
 * 자리를 바꾸는 호실이 어긋나지 않는다.
 *
 * <ul>
 *   <li>범위: 이 회원 자리가 연결됨·공유 중단인 호실({@link Party#isOccupied}과 같은 상태)
 *   <li>운명: {@link RoomSeats#withdrawalFateOf} → {@link WithdrawalFate#of}
 * </ul>
 *
 * <p>읽기만 하고 잠그지 않는다. 잠금은 부르는 쪽이 한다.
 */
@Component
@RequiredArgsConstructor
class WithdrawalRooms {

  private static final EnumSet<PartyStatus> OCCUPIED =
      EnumSet.of(PartyStatus.CONNECTED, PartyStatus.SHARING_STOPPED);

  private final PartyRepository parties;
  private final RoomRecordRepository rooms;

  /**
   * 이 회원이 앉아 있는 호실, ID 순. 순서는 PostgreSQL {@code uuid} 순서(바이트 순서)와 같은 16진 글자 순이다. {@link
   * UUID#compareTo}는 부호 있는 비교라 DB의 {@code ORDER BY room_record_id}와 다를 수 있어 쓰지 않는다(탈퇴의 호실 잠금 순서,
   * #424).
   */
  List<UUID> occupiedRoomIds(UUID memberId) {
    return parties.findByMemberIdAndStatusIn(memberId, OCCUPIED).stream()
        .map(Party::getRoomRecordId)
        .distinct()
        .sorted(Comparator.comparing(UUID::toString))
        .toList();
  }

  /**
   * {@link #occupiedRoomIds}의 호실마다 내 자리·상대 자리·운명을 같은 순서로 준다. 호실 수와 상관없이 쿼리가 셋이다(자리 목록, 호실, 두 자리).
   * 당사자인 호실이 없으면 빈 목록이다.
   */
  List<Fated> fatesOf(UUID memberId) {
    List<UUID> roomIds = occupiedRoomIds(memberId);
    if (roomIds.isEmpty()) {
      return List.of();
    }
    Map<UUID, RoomRecord> byId =
        rooms.findAllById(roomIds).stream()
            .collect(Collectors.toMap(RoomRecord::getId, Function.identity()));
    Map<UUID, List<Party>> seatsByRoom =
        parties.findByRoomRecordIdIn(roomIds).stream()
            .collect(Collectors.groupingBy(Party::getRoomRecordId));
    return roomIds.stream()
        .map(id -> {
          RoomSeats seats = new RoomSeats(byId.get(id), seatsByRoom.get(id));
          Party mine = seats.seatOf(memberId);
          return new Fated(
              seats.room(), mine, seats.counterpartOf(mine), seats.withdrawalFateOf(mine));
        })
        .toList();
  }

  /**
   * 탈퇴가 닿는 호실 하나.
   *
   * @param room 호실 기록
   * @param mine 이 회원의 자리
   * @param counterpart 지금 상대 자리
   * @param fate 이 회원이 탈퇴하면 이 호실 기록이 어떻게 되는지
   */
  record Fated(RoomRecord room, Party mine, Party counterpart, WithdrawalFate fate) {}
}
