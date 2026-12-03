package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.room.dto.AutocloseDue;
import com.chilsuitjo.back.room.dto.MemberRoom;
import com.chilsuitjo.back.room.dto.RoomPartSummary;
import com.chilsuitjo.back.room.dto.RoomPartView;
import com.chilsuitjo.back.room.dto.WithdrawalImpact;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.RoomRecordRepository;
import com.chilsuitjo.back.room.rule.RoomStatus;
import com.chilsuitjo.back.room.rule.WithdrawalReveal;
import com.chilsuitjo.back.room.rule.WithdrawalUnseen;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link RoomQueryService}의 진짜 구현. 부위({@code state.room_part}, #140)와 내 호실 범위(#393)를 읽기만 한다.
 *
 * <p>내 호실 범위는 엔티티·Repository로 읽는다. 부위({@link #findPart})는 room 엔티티가 들어오기 전(#140)에 만든 네이티브 쿼리를 그대로
 * 쓴다. {@code JdbcTemplate}이 아니라 {@link EntityManager}를 쓰는 것은 같은 트랜잭션에서 JPA로 저장하고 아직 flush하지 않은 부위도
 * 보이게 하려는 것이다(Hibernate가 네이티브 쿼리 전에 flush한다).
 */
@Service
public class JpaRoomQueryService implements RoomQueryService {

  @PersistenceContext private EntityManager entityManager;

  private final PartViews partViews;
  private final RoomRecordRepository rooms;
  private final PartyRepository parties;
  private final WithdrawalRooms withdrawalRooms;
  private final ActionReader actionReader;
  private final List<WithdrawalDrafts> withdrawalDrafts;

  public JpaRoomQueryService(
      PartViews partViews,
      RoomRecordRepository rooms,
      PartyRepository parties,
      WithdrawalRooms withdrawalRooms,
      ActionReader actionReader,
      List<WithdrawalDrafts> withdrawalDrafts) {
    this.actionReader = actionReader;
    this.withdrawalDrafts = withdrawalDrafts;
    this.partViews = partViews;
    this.rooms = rooms;
    this.parties = parties;
    this.withdrawalRooms = withdrawalRooms;
  }

  /**
   * 내 호실 목록({@link RoomViewService#list})과 같은 쿼리({@code findMine})를 상한 없이 쓰고, 자리는 한 번에 읽는다. 그래서 호실
   * 수와 상관없이 쿼리가 둘이다. {@code joinedAway}는 목록과 같은 {@link JpaRoomGateReader#memberGate}, {@code asOf}는
   * 호실 상세와 같은 {@link RoomSeats#visibleCutoffFor}로 정해 따로 계산하지 않는다.
   */
  @Override
  @Transactional(readOnly = true)
  public List<MemberRoom> roomsOf(UUID memberId) {
    List<RoomRecord> mine = rooms.findMine(memberId, Limit.unlimited());
    if (mine.isEmpty()) {
      return List.of();
    }
    Map<UUID, List<Party>> seatsByRoom =
        parties.findByRoomRecordIdIn(mine.stream().map(RoomRecord::getId).toList()).stream()
            .collect(Collectors.groupingBy(Party::getRoomRecordId));
    return mine.stream()
        .map(room -> memberRoom(new RoomSeats(room, seatsByRoom.get(room.getId())), memberId))
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<AutocloseDue> autocloseDue(Instant until, Instant afterDue, UUID afterId, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit은 1 이상이어야 해요");
    }
    return rooms.findAutocloseDue(until, afterDue, afterId, Limit.of(limit)).stream()
        .map(room -> new AutocloseDue(room.getId(), room.getAutocloseDueAt()))
        .toList();
  }

  /** 거주 종료일 때만 기한을 준다. 정산 완료 호실도 기한 칸은 남아 있어({@code RoomSettlement.settle}) 상태로 거른다. */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Instant> autocloseDueAt(UUID roomRecordId) {
    return rooms
        .findById(roomRecordId)
        .filter(room -> room.getStatus() == RoomStatus.ENDED)
        .map(RoomRecord::getAutocloseDueAt);
  }

  /**
   * 탈퇴 처리({@link RoomWithdrawalService})와 같은 범위·판단({@link WithdrawalRooms#fatesOf})으로 호실마다 한 칸에 센다.
   * 상대 수는 공동 기록 호실의 상대 자리 회원을 겹치지 않게 센다. 공동 기록 호실의 두 기록 수는 탈퇴 저장·#775 ②와 같은 규칙({@link
   * WithdrawalUnseen}·{@link WithdrawalReveal})으로 행동 기록에서 센다(KEEP-4e, #314 7311473259·7313832422).
   * 공유를 그만둔 자리가 없는 호실은 행동을 읽지 않는다.
   */
  @Override
  @Transactional(readOnly = true)
  public WithdrawalImpact withdrawalImpact(UUID memberId) {
    List<UUID> shared = new ArrayList<>();
    List<UUID> unsettledShared = new ArrayList<>();
    Set<UUID> counterparts = new HashSet<>();
    int solo = 0;
    int bothWithdrawn = 0;
    int unseen = 0;
    int revealed = 0;
    for (WithdrawalRooms.Fated fated : withdrawalRooms.fatesOf(memberId)) {
      switch (fated.fate()) {
        case SOLO -> solo++;
        case BOTH_WITHDRAWN -> bothWithdrawn++;
        case SHARED -> {
          RoomRecord room = fated.room();
          shared.add(room.getId());
          if (!room.isSettled()) {
            unsettledShared.add(room.getId());
          }
          if (fated.counterpart().getMemberId() != null) {
            counterparts.add(fated.counterpart().getMemberId());
          }
          Party mine = fated.mine();
          Instant counterpartStopped = fated.counterpart().getSharingStoppedAt();
          if (mine.getSharingStoppedAt() != null || counterpartStopped != null) {
            var actions = actionReader.findByRoom(room.getId());
            unseen +=
                WithdrawalUnseen.of(
                        actions,
                        mine.getSide(),
                        mine.getSharingStoppedAt(),
                        draftCases(room.getId(), mine, counterpartStopped, actions))
                    .records();
            revealed +=
                WithdrawalReveal.count(
                    actions, mine.getSide(), mine.getSharingStoppedAt(), counterpartStopped);
          }
        }
      }
    }
    return new WithdrawalImpact(
        shared, unsettledShared, counterparts.size(), solo, bothWithdrawn, unseen, revealed);
  }

  /**
   * 탈퇴하면 #775 ①이 맡을 수리 건 머리(KEEP-4e, #314 7315331443). 탈퇴 저장과 같은 고르기({@link WithdrawalDrafts}의
   * {@code REPAIR_CASE} 구현)를 쓰되, 탈퇴 저장은 그 전에 {@link ShownOnWithdrawal}로 상대가 그만둔 동안의 건을 보이게 채우므로
   * 여기서도 그 건을 뺀다: 상대가 지금 공유를 그만둔 채면 내가 그만둔 시각까지(그만두지 않았으면 모두) 등록한 건은 ①이 아니다({@code
   * RepairShownOnWithdrawal}과 같은 기준). 실제 삭제 목록은 탈퇴 저장(#775)이 넣고 여기서는 세기만 한다.
   */
  private Set<UUID> draftCases(
      UUID roomId, Party mine, Instant counterpartStopped, List<ActionEntry> actions) {
    Set<UUID> drafts = new HashSet<>();
    for (WithdrawalDrafts each : withdrawalDrafts) {
      if (each.kind() == TargetKind.REPAIR_CASE) {
        drafts.addAll(each.draftsOf(roomId, mine.getSide()));
      }
    }
    if (counterpartStopped == null) {
      return drafts;
    }
    Instant myStop = mine.getSharingStoppedAt();
    Set<UUID> revealed = new HashSet<>();
    for (ActionEntry entry : actions) {
      if (entry.type() == ActionType.REGISTER
          && entry.actorSide() == mine.getSide()
          && entry.target() != null
          && entry.target().kind() == TargetKind.REPAIR_CASE
          && (myStop == null || !entry.createdAt().isAfter(myStop))) {
        revealed.add(entry.target().id());
      }
    }
    drafts.removeAll(revealed);
    return drafts;
  }

  private static MemberRoom memberRoom(RoomSeats seats, UUID memberId) {
    Party me = seats.seatOf(memberId);
    Instant asOf = seats.visibleCutoffFor(me);
    return new MemberRoom(
        seats.room().getId(),
        me.getSide(),
        seats.room().getStatus(),
        JpaRoomGateReader.memberGate(seats, me).joinedAway(),
        asOf != null,
        asOf,
        // 호실 상세 autocloseDueAt과 같은 규칙(#819): 거주 종료일 때만, 정산 완료 뒤 남은 칸 값은 주지 않는다
        seats.room().getStatus() == RoomStatus.ENDED ? seats.room().getAutocloseDueAt() : null,
        seats.room().getEndedAt());
  }

  /** 부위 목록과 같은 계산({@link PartViews#one})을 쓴다. 목록과 등록 판단이 어긋나지 않게 따로 계산하지 않는다(#183). */
  @Override
  public RoomPartSummary findPartAsSeenBy(UUID roomRecordId, UUID roomPartId, UUID memberId) {
    RoomPartView seen = partViews.one(roomRecordId, memberId, roomPartId);
    return new RoomPartSummary(seen.name(), seen.hidden(), seen.enabled());
  }

  /** {@link #findPartAsSeenBy}와 같은 계산({@link PartViews#some})을 한 번에 한다. */
  @Override
  public Map<UUID, RoomPartSummary> findPartsAsSeenBy(
      UUID memberId, Map<UUID, ? extends Collection<UUID>> partsByRoom) {
    Map<UUID, RoomPartSummary> result = new HashMap<>();
    partViews
        .some(memberId, partsByRoom)
        .forEach((partId, seen) ->
            result.put(partId, new RoomPartSummary(seen.name(), seen.hidden(), seen.enabled())));
    return result;
  }

  @Override
  public RoomPartSummary findPart(UUID roomRecordId, UUID roomPartId) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(
                "SELECT name, hidden_at IS NOT NULL, enabled FROM state.room_part"
                    + " WHERE id = :part AND room_record_id = :room")
            .setParameter("part", roomPartId)
            .setParameter("room", roomRecordId)
            .getResultList();
    if (rows.isEmpty()) {
      // 없는 부위와 다른 호실의 부위를 구별하지 않는다(ROOM-2a)
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    Object[] row = rows.getFirst();
    return new RoomPartSummary((String) row[0], (Boolean) row[1], (Boolean) row[2]);
  }

  @Override
  public Map<UUID, RoomPartSummary> findParts(UUID roomRecordId, Collection<UUID> roomPartIds) {
    Set<UUID> wanted = new HashSet<>(roomPartIds);
    if (wanted.isEmpty()) {
      return Map.of();
    }
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(
                "SELECT id, name, hidden_at IS NOT NULL, enabled FROM state.room_part"
                    + " WHERE id IN (:parts) AND room_record_id = :room")
            .setParameter("parts", wanted)
            .setParameter("room", roomRecordId)
            .getResultList();
    if (rows.size() != wanted.size()) {
      // 없는 부위와 다른 호실의 부위를 구별하지 않는다(ROOM-2a, findPart와 같음)
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    Map<UUID, RoomPartSummary> parts = new HashMap<>();
    for (Object[] row : rows) {
      parts.put(
          (UUID) row[0], new RoomPartSummary((String) row[1], (Boolean) row[2], (Boolean) row[3]));
    }
    return parts;
  }
}
