package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RoomPhase;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.room.rule.PartyStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * {@link CounterpartReader}의 진짜 구현(notification이 두고 room이 구현, 09 3장 "기다림·통지"). {@code
 * state.room_record}·{@code state.party}·{@code state.member}를 읽기만 한다(#140).
 *
 * <p>값을 옮기는 법:
 *
 * <ul>
 *   <li>호실 단계: {@code room_record.status}(LIVING·ENDED·SETTLED)를 그대로 {@link RoomPhase}로
 *   <li>자리: {@code party.status}를 {@link PartyPresence}로. 05의 {@code SHARING_STOPPED}는 {@link
 *       PartyPresence#CONNECTED} + {@code sharingStoppedAt}이다({@code PartyPresence} 설명)
 *   <li>그 측의 {@code party} 행이 없으면 빈 자리({@link PartyFacts#empty()}, 초대 전)
 *   <li>문자 설정: 연결된 회원(탈퇴 아님)의 {@code member.sms_enabled}. 회원이 아니면 거짓
 *   <li>문자 그만 받음({@code optedOut}): 자리가 초대됨이고 {@code invite_phone}이 비었을 때만 참(#83 7258751441). 초대됨인데
 *       번호가 빈 자리는 이 호실 링크의 [문자 그만 받기]({@code JpaInvitePhoneOptOuts})로만 생긴다. 초대·번호 고치기는 번호를 꼭 채우고,
 *       연결·탈퇴는 상태도 바꾼다. 그래서 링크·행동 기록이나 수신 거부 목록을 읽지 않는다. 다른 호실에서 그만 받은 번호가 남은 자리는 거짓이다(그 사실은 이 호실에
 *       보이지 않는다, 03 3-1). 다시 초대해 번호가 채워지면 바로 거짓이다. 번호 값은 읽지 않고 비었는지만 본다
 * </ul>
 *
 * <p><b>아직 채우지 않는 칸</b>: {@code maskedName}은 늘 null이다. 가린 이름은 진짜 {@code MemberQueryService}(A)가 있어야
 * 읽을 수 있다. 지금 이 칸을 읽는 곳은 없고, 처음 쓰는 문자 보내기 기능 PR에서 채운다. 그 전에 이 칸으로 판단하는 코드를 더하지 않는다.
 *
 * <p>room 엔티티가 아직 없어서 네이티브 쿼리로 읽는다. 같은 트랜잭션에서 JPA로 저장하고 flush하지 않은 행도 보이게 {@link EntityManager}를
 * 쓴다(Hibernate가 네이티브 쿼리 전에 flush한다). pipeline이 호실을 잠근 뒤 같은 트랜잭션에서 부르므로 트랜잭션을 따로 열지 않는다.
 */
@Service
public class JpaCounterpartReader implements CounterpartReader {

  @PersistenceContext private EntityManager entityManager;

  @Override
  public RoomParties read(UUID roomRecordId, PartySide mySide) {
    RoomPhase phase = phase(roomRecordId);
    return of(phase, parties(roomRecordId), mySide);
  }

  /** 호실 수와 상관없이 두 번 읽는다(호실 단계 한 번, 자리 한 번). 값은 {@link #read}와 같다(#679). */
  @Override
  public Map<UUID, RoomParties> readAll(Map<UUID, PartySide> mySideByRoom) {
    if (mySideByRoom.isEmpty()) {
      return Map.of();
    }
    List<UUID> roomIds = List.copyOf(mySideByRoom.keySet());
    @SuppressWarnings("unchecked")
    List<Object[]> phaseRows =
        entityManager
            .createNativeQuery("SELECT id, status FROM state.room_record WHERE id IN (:rooms)")
            .setParameter("rooms", roomIds)
            .getResultList();
    Map<UUID, RoomPhase> phases = new HashMap<>();
    for (Object[] row : phaseRows) {
      phases.put((UUID) row[0], RoomPhase.valueOf((String) row[1]));
    }
    if (phases.size() != roomIds.size()) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    Map<UUID, Map<PartySide, PartyFacts>> sidesByRoom = new HashMap<>();
    for (Object[] row : partyRows(roomIds)) {
      sidesByRoom
          .computeIfAbsent((UUID) row[7], room -> new EnumMap<>(PartySide.class))
          .put(PartySide.valueOf((String) row[1]), facts(row));
    }
    Map<UUID, RoomParties> result = new LinkedHashMap<>();
    mySideByRoom.forEach((roomRecordId, mySide) ->
        result.put(
            roomRecordId,
            of(
                phases.get(roomRecordId),
                sidesByRoom.getOrDefault(roomRecordId, Map.of()),
                mySide)));
    return result;
  }

  private static RoomParties of(
      RoomPhase phase, Map<PartySide, PartyFacts> sides, PartySide mySide) {
    PartySide other = mySide == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
    return new RoomParties(
        phase,
        sides.getOrDefault(mySide, PartyFacts.empty()),
        sides.getOrDefault(other, PartyFacts.empty()));
  }

  private RoomPhase phase(UUID roomRecordId) {
    List<?> rows =
        entityManager
            .createNativeQuery("SELECT status FROM state.room_record WHERE id = :room")
            .setParameter("room", roomRecordId)
            .getResultList();
    if (rows.isEmpty()) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    return RoomPhase.valueOf((String) rows.getFirst());
  }

  private Map<PartySide, PartyFacts> parties(UUID roomRecordId) {
    Map<PartySide, PartyFacts> sides = new EnumMap<>(PartySide.class);
    for (Object[] row : partyRows(List.of(roomRecordId))) {
      sides.put(PartySide.valueOf((String) row[1]), facts(row));
    }
    return sides;
  }

  /** 자리 행. 칸 순서는 {@link #facts}가 읽는 0~6번과 호실 ID(7번)다. */
  private List<Object[]> partyRows(List<UUID> roomIds) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(
                "SELECT p.id, p.side, p.member_id, p.status, p.sharing_stopped_at, m.sms_enabled,"
                    + " p.invite_phone IS NULL, p.room_record_id"
                    + " FROM state.party p LEFT JOIN state.member m ON m.id = p.member_id"
                    + " WHERE p.room_record_id IN (:rooms)")
            .setParameter("rooms", roomIds)
            .getResultList();
    return rows;
  }

  private static PartyFacts facts(Object[] row) {
    PartyPresence presence = presence(PartyStatus.valueOf((String) row[3]));
    UUID memberId = presence == PartyPresence.WITHDRAWN ? null : (UUID) row[2];
    boolean smsEnabled = memberId != null && Boolean.TRUE.equals(row[5]);
    boolean optedOut = presence == PartyPresence.INVITED && Boolean.TRUE.equals(row[6]);
    return new PartyFacts(
        (UUID) row[0], memberId, presence, instant(row[4]), smsEnabled, optedOut, null);
  }

  /** 05 {@code party.status} → notification의 자리 값. 공유 중단은 연결된 자리다. */
  static PartyPresence presence(PartyStatus status) {
    return switch (status) {
      case EMPTY -> PartyPresence.EMPTY;
      case NUMBER_ONLY -> PartyPresence.NUMBER_ONLY;
      case INVITED -> PartyPresence.INVITED;
      case CONNECTED, SHARING_STOPPED -> PartyPresence.CONNECTED;
      case REJECTED -> PartyPresence.REJECTED;
      case WITHDRAWN -> PartyPresence.WITHDRAWN;
    };
  }

  /** 드라이버·Hibernate 판에 따라 timestamptz가 다른 타입으로 오므로 하나로 맞춘다. */
  private static Instant instant(Object value) {
    return switch (value) {
      case null -> null;
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case Timestamp t -> t.toInstant();
      default -> throw new IllegalStateException("시각 타입을 알 수 없어요: " + value.getClass());
    };
  }
}
