package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.global.response.CursorPage;
import com.chilsuitjo.back.member.service.TermsVersions;
import com.chilsuitjo.back.room.dto.RoomRegion;
import com.chilsuitjo.back.room.dto.SharingEvent;
import com.chilsuitjo.back.room.dto.SharingHistory;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.Region;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.RegionRepository;
import com.chilsuitjo.back.room.repository.RoomRecordRepository;
import com.chilsuitjo.back.room.rule.ShareReconsent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 설정 공유 내역(06 4-2 {@code GET /api/me/sharing}, S-18, CONS-2·3, #747). 읽기만 한다.
 *
 * <p>대상은 내가 당사자인 호실({@link RoomRecordRepository#findMine}, 합류 전 기록 포함) 가운데 <b>내가</b> 공유 동의를 남긴
 * 호실이다. 행동은 측이 아니라 회원({@code actor_member_id})으로 골라({@link ActionReader#findByMember}) 같은 측 자리에 있던
 * 다른 회원이나 상대의 동의는 나오지 않는다. 회원 한 명의 호실 수만큼만 읽고, 호실마다 따로 조회하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class SharingHistoryService {

  /** 공유 내역에 보이는 행동. */
  static final Set<ActionType> SHARING_TYPES =
      Set.of(ActionType.SHARE_CONSENT, ActionType.STOP_SHARING, ActionType.RESUME_SHARING);

  /**
   * PostgreSQL {@code uuid}의 순서(16바이트 부호 없는 비교). 목록·커서를 {@code GET /api/rooms}의 {@code order by
   * r.id desc}와 같게 맞춘다. {@link UUID#compareTo}는 부호 있는 비교라 쓰지 않는다.
   */
  private static final Comparator<UUID> DB_ORDER =
      Comparator.comparing(UUID::getMostSignificantBits, Long::compareUnsigned)
          .thenComparing(UUID::getLeastSignificantBits, Long::compareUnsigned);

  private final RoomRecordRepository rooms;
  private final PartyRepository parties;
  private final RegionRepository regions;
  private final ActionReader actions;
  private final SharingEntry sharingEntry;
  private final TermsVersions termsVersions;

  /**
   * 내 공유 내역, 새 호실부터 {@code size}개. {@code cursor}는 앞 쪽 응답의 {@code nextCursor}다. 형식이 틀리거나 크기가 범위 밖이면
   * {@code VALIDATION_FAILED}다(06 4-0 "목록", {@code GET /api/rooms}와 같음).
   */
  @Transactional(readOnly = true)
  public CursorPage<SharingHistory> list(UUID memberId, String cursor, int size) {
    if (size < 1 || size > RoomViewService.MAX_SIZE) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    UUID after = cursor == null ? null : parseCursor(cursor);
    List<RoomRecord> mine = rooms.findMine(memberId, Limit.unlimited());
    if (mine.isEmpty()) {
      return new CursorPage<>(List.of(), null);
    }
    Map<UUID, List<ActionEntry>> eventsByRoom =
        actions
            .findByMember(memberId, mine.stream().map(RoomRecord::getId).toList(), SHARING_TYPES)
            .stream()
            .collect(Collectors.groupingBy(ActionEntry::roomRecordId));

    // findMine은 이미 ID 역순이다. 내가 동의한 호실만 남기고 커서 뒤부터 자른다
    List<RoomRecord> page =
        mine.stream()
            .filter(room -> consented(eventsByRoom.get(room.getId())))
            .filter(room -> after == null || DB_ORDER.compare(room.getId(), after) < 0)
            .limit(size + 1L)
            .toList();
    boolean more = page.size() > size;
    List<RoomRecord> shown = more ? page.subList(0, size) : page;
    if (shown.isEmpty()) {
      return new CursorPage<>(List.of(), null);
    }

    Map<UUID, List<Party>> seatsByRoom =
        parties.findByRoomRecordIdIn(shown.stream().map(RoomRecord::getId).toList()).stream()
            .collect(Collectors.groupingBy(Party::getRoomRecordId));
    Map<String, Region> regionByCode =
        regions
            .findAllById(shown.stream().map(RoomRecord::getRegionCode).distinct().toList())
            .stream()
            .collect(Collectors.toMap(Region::getCode, Function.identity()));

    List<SharingHistory> items =
        shown.stream()
            .map(room ->
                item(
                    room,
                    new RoomSeats(room, seatsByRoom.get(room.getId())),
                    regionByCode.get(room.getRegionCode()),
                    eventsByRoom.get(room.getId()),
                    memberId))
            .toList();
    return new CursorPage<>(items, more ? shown.getLast().getId().toString() : null);
  }

  private static boolean consented(List<ActionEntry> events) {
    return events != null
        && events.stream().anyMatch(event -> event.type() == ActionType.SHARE_CONSENT);
  }

  private SharingHistory item(
      RoomRecord room, RoomSeats seats, Region region, List<ActionEntry> events, UUID memberId) {
    if (region == null) {
      // room_record.region_code는 region을 가리키는 FK라 생길 수 없다
      throw new IllegalStateException("코드표에 없는 법정동이에요: " + room.getRegionCode());
    }
    Party mine = seats.seatOf(memberId);
    RoomGate gate = JpaRoomGateReader.memberGate(seats, mine);
    return new SharingHistory(
        room.getId(),
        room.getAlias(),
        RoomRegion.of(region),
        room.getStatus(),
        mine.getSide(),
        mine.getStatus(),
        seats.counterpartOf(mine).getStatus(),
        gate.joinedAway(),
        mine.getSharingStoppedAt(),
        events.stream().map(SharingHistoryService::event).toList(),
        actions(gate, mine, seats.counterpartOf(mine), events));
  }

  /** 호실 상세와 같은 공유 버튼에, 다시 동의할 사람이면 {@code reconsent-sharing}을 더한다(CONS-2c). */
  private List<String> actions(
      RoomGate gate, Party mine, Party counterpart, List<ActionEntry> events) {
    List<String> names =
        new ArrayList<>(RoomViewService.sharingActions(gate, mine, counterpart, sharingEntry));
    if (gate.rejection(ActionType.SHARE_CONSENT).isEmpty()
        && ShareReconsent.needed(mine.getStatus(), events, termsVersions.shareConsent())) {
      names.add(ShareReconsent.ACTION);
    }
    return List.copyOf(names);
  }

  private static SharingEvent event(ActionEntry entry) {
    Object version = entry.payload().get("consentVersion");
    return new SharingEvent(
        entry.type(),
        entry.createdAt(),
        entry.type() == ActionType.SHARE_CONSENT && version != null ? version.toString() : null);
  }

  private static UUID parseCursor(String cursor) {
    try {
      return UUID.fromString(cursor);
    } catch (IllegalArgumentException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
  }
}
