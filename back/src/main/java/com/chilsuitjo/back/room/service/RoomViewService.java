package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.global.response.CursorPage;
import com.chilsuitjo.back.member.service.TermsVersions;
import com.chilsuitjo.back.room.dto.RoomDetail;
import com.chilsuitjo.back.room.dto.RoomRegion;
import com.chilsuitjo.back.room.dto.RoomSummary;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.Region;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.RegionRepository;
import com.chilsuitjo.back.room.repository.RoomRecordRepository;
import com.chilsuitjo.back.room.rule.NextStep;
import com.chilsuitjo.back.room.rule.PartyState;
import com.chilsuitjo.back.room.rule.PartyTransitions;
import com.chilsuitjo.back.room.rule.RoomStatus;
import com.chilsuitjo.back.room.rule.ShareReconsent;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 내 호실 목록과 호실 상세(06 4-3 {@code GET /api/rooms}·{@code GET /api/rooms/{id}}, ROOM-1·2). 읽기만 한다. */
@Service
@RequiredArgsConstructor
public class RoomViewService {

  /** 목록 한 쪽의 기본 크기(06 4-0 "목록"). */
  public static final int DEFAULT_SIZE = 20;

  /** 목록 한 쪽의 최대 크기. */
  public static final int MAX_SIZE = 100;

  /**
   * 호실 상세 {@code availableActions}에 넣는 행동과 이름(API 끝 단어, 06 4-0). 지금 API가 있는 행동만 둔다(decisions
   * 2026-11-24). 거주 종료({@code move-out}·{@code confirm}·{@code reject})는 측과 요청 상태로 갈려서 {@link
   * RoomEndActions}가 따로 더한다(#445). 상대 초대·번호 고쳐 다시 초대는 만든 측과 상대 자리 상태로 갈려서 {@link #inviteActions}가
   * 따로 더한다(#430).
   *
   * <p>{@code inspections}는 <b>입주 점검 시작만</b> 뜻한다(#357). 같은 주소({@code POST
   * /api/rooms/{id}/inspections}, 본문 {@code kind: MOVE_OUT})를 쓰는 퇴거 점검 시작은 이름 하나에 두 행동을 담을 수 없어
   * {@link #MOVE_OUT_INSPECTION}으로 따로 더한다(#660).
   */
  private static final Map<ActionType, String> ACTION_NAMES = actionNames();

  /**
   * 퇴거 점검 시작 버튼의 이름({@code POST /api/rooms/{id}/inspections}에 {@code kind: MOVE_OUT}, 06 4-3,
   * #660). 실제 시작과 같은 판단이다: 호실 단위 거절({@code START_INSPECTION})이 없고 그 호실에 퇴거 점검이 없을 때. 거주 종료 뒤에도 정산
   * 완료 전이면 들어간다(03 A "퇴거 점검 시작").
   */
  static final String MOVE_OUT_INSPECTION = "move-out-inspections";

  /** 공유 그만두기 버튼의 이름({@code POST /api/rooms/{id}/stop-sharing}). {@link #sharingActions}가 더한다. */
  static final String STOP_SHARING = "stop-sharing";

  /** 다시 공유하기 버튼의 이름({@code POST /api/rooms/{id}/resume-sharing}). {@link #sharingActions}가 더한다. */
  static final String RESUME_SHARING = "resume-sharing";

  /** 상대 초대 버튼의 이름({@code POST /api/rooms/{id}/invite}, 06 4-3 ROOM-4, #430). */
  static final String INVITE = "invite";

  /**
   * 번호 고쳐 다시 초대 버튼의 이름({@code POST /api/rooms/{id}/counterpart-phone}, 06 4-3 ROOM-4·LINK-4, #430).
   */
  static final String COUNTERPART_PHONE = "counterpart-phone";

  private final RoomRecordRepository rooms;
  private final PartyRepository parties;
  private final RegionRepository regions;
  private final RoomGateReader gates;
  private final ActionReader actions;
  private final InspectionStartCheck inspectionStarts;
  private final RoomEndActions endActions;
  private final SharingEntry sharingEntry;
  private final TermsVersions termsVersions;

  /**
   * 내가 당사자인 호실 기록, 새것부터 {@code size}개. 합류 전 기록도 쓴 사람에게는 보인다(03 3-1). {@code cursor}는 앞 쪽 응답의 {@code
   * nextCursor}다. 형식이 틀리거나 크기가 범위 밖이면 {@code VALIDATION_FAILED}다.
   */
  @Transactional(readOnly = true)
  public CursorPage<RoomSummary> list(UUID memberId, String cursor, int size) {
    if (size < 1 || size > MAX_SIZE) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    Limit limit = Limit.of(size + 1);
    List<RoomRecord> page =
        cursor == null
            ? rooms.findMine(memberId, limit)
            : rooms.findMineBefore(memberId, parseCursor(cursor), limit);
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

    List<RoomSummary> items =
        shown.stream()
            .map(room -> summary(room, seatsByRoom.get(room.getId()), regionByCode, memberId))
            .toList();
    return new CursorPage<>(items, more ? shown.getLast().getId().toString() : null);
  }

  /**
   * 호실 상세. 없는 호실과 남의 호실은 같은 {@code NOT_FOUND}다(ROOM-2a).
   *
   * <p>{@code availableActions}는 실제 요청과 같은 판단으로 만든다: 잠그지 않는 {@link RoomGateReader#read}로 읽은 값의
   * {@code RoomGate.rejection}(pipeline 3단계와 같음). 도메인 규칙이 있는 행동은 그 도메인의 같은 판단을 더 본다(입주 점검 시작은
   * {@link InspectionStartCheck}). 화면을 연 뒤 상태가 바뀌면 요청이 서버에서 다시 검사되어 거절된다.
   *
   * <p>공유를 그만둔 뒤에는 그 시각을 {@code asOf}로 준다(03 3-1, 불변식 18, {@code RoomSeats.visibleCutoffFor}). 요약 칸
   * 가운데 상태(거주 종료·정산 완료)는 그 뒤에도 양쪽에 보이는 예외다.
   */
  @Transactional(readOnly = true)
  public RoomDetail detail(UUID roomRecordId, UUID memberId) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    RoomRecord room =
        rooms.findById(roomRecordId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    RoomSeats seats = new RoomSeats(room, parties.findByRoomRecordId(roomRecordId));
    Party mine = seats.seatOf(memberId);
    List<String> available = new ArrayList<>();
    ACTION_NAMES.entrySet().stream()
        .filter(action -> gate.rejection(action.getKey()).isEmpty())
        .filter(action -> allowedByDomain(action.getKey(), roomRecordId, mine))
        .map(Map.Entry::getValue)
        .forEach(available::add);
    if (gate.rejection(ActionType.START_INSPECTION).isEmpty()
        && inspectionStarts.canStartMoveOut(roomRecordId, mine.getSide())) {
      available.add(MOVE_OUT_INSPECTION);
    }
    available.addAll(endActions.actions(roomRecordId, mine.getSide(), gate));
    Party counterpart = seats.counterpartOf(mine);
    available.addAll(inviteActions(room, mine, counterpart, gate));
    available.addAll(sharingActions(gate, mine, counterpart, sharingEntry));
    if (gate.rejection(ActionType.SHARE_CONSENT).isEmpty()
        && ShareReconsent.needed(
            mine.getStatus(),
            actions.findByMember(memberId, List.of(roomRecordId), Set.of(ActionType.SHARE_CONSENT)),
            termsVersions.shareConsent())) {
      available.add(ShareReconsent.ACTION);
    }
    // 행동 기록은 필요한 칸(공유 중단 뒤 입주일, 답한 거주 종료 요청, 거주 종료 이유)이 있을 때만 한 번 읽는다
    Supplier<List<ActionEntry>> roomActions = once(() -> actions.findByRoom(roomRecordId));
    Instant cutoff = seats.visibleCutoffFor(mine);
    // 상대 번호는 만든 측이 적은 값이라 그 측에만 가린 모양으로 준다(03 "가린 번호만", #407 리뷰)
    String maskedPhone =
        mine.getSide() == room.getCreatedBySide()
            ? counterpart.maskedInvitePhone().orElse(null)
            : null;
    return new RoomDetail(
        room.getId(),
        room.getAlias(),
        region(room.getRegionCode()),
        visibleMoveInDate(
            room, mine, cutoff != null ? cutoff : seats.departedCutoffFor(mine), roomActions),
        room.getStatus(),
        mine.getSide(),
        room.getCreatedBySide(),
        mine.getStatus(),
        counterpart.getStatus(),
        gate.joinedAway(),
        cutoff,
        room.getCreatedAt(),
        List.copyOf(available),
        maskedPhone,
        endActions.endRequest(roomRecordId, roomActions),
        room.getEndedAt(),
        room.getEndedAt() == null ? null : RoomEndActions.endSoloReason(roomActions.get()),
        // 정산 완료 뒤에도 칸 값은 남아 있어(RoomSettlement.settle) 상태로 거른다
        room.getStatus() == RoomStatus.ENDED ? room.getAutocloseDueAt() : null);
  }

  /**
   * 공유 그만두기·다시 공유하기 버튼(06 4-3 {@code stop-sharing}·{@code resume-sharing}, CONS-3). 실제 요청과 같은 판단이다:
   * 호실 단위 거절({@link RoomGate#rejection})이 없고, 자리 규칙 {@link PartyTransitions#stoppable}·{@link
   * PartyTransitions#resumable}이 참일 때. 다시 공유는 미리보기 뒤 기록 비교({@code VERSION_CONFLICT})를 여기서 보지 않는다.
   */
  static List<String> sharingActions(
      RoomGate gate, Party mine, Party counterpart, SharingEntry entry) {
    PartyState now = PartyState.ofSharing(mine.getStatus(), counterpart.getStatus());
    List<String> names = new ArrayList<>(1);
    if (entry.opens(ActionType.STOP_SHARING, mine.getStatus())
        && gate.rejection(ActionType.STOP_SHARING).isEmpty()
        && PartyTransitions.stoppable(now)) {
      names.add(STOP_SHARING);
    }
    if (entry.opens(ActionType.RESUME_SHARING, mine.getStatus())
        && gate.rejection(ActionType.RESUME_SHARING).isEmpty()
        && PartyTransitions.resumable(now)) {
      names.add(RESUME_SHARING);
    }
    return names;
  }

  /**
   * 보는 사람에게 보이는 입주일(불변식 18, #190). 비어 있던 입주일은 입주 점검 시작이 채우고, 그 사실은 그 행동의 payload {@value
   * RoomMoveInDates#FILLED_PAYLOAD_KEY}에 남는다({@link RoomMoveInDates}). 보이는 범위가 고정된 뒤({@code
   * cutoff}) 상대 측이 채운 입주일이면 보는 사람에게는 비어 있는 것으로 준다. 호실을 만들 때 적은 입주일은 공유 중단보다 늘 먼저라 그대로 보인다. 상대가
   * 탈퇴했으면 {@code cutoff} 대신 탈퇴 기준 시각({@link RoomSeats#departedCutoffFor})으로 본다: 탈퇴자 자신의 공유 중단 뒤 채운
   * 입주일은 계속 비어 있고, 내가 그만둔 동안 탈퇴자가 채운 입주일은 보인다(03 6-4, decisions 2026-11-30 (라)).
   */
  private static LocalDate visibleMoveInDate(
      RoomRecord room, Party mine, Instant cutoff, Supplier<List<ActionEntry>> roomActions) {
    if (room.getMoveInDate() == null || cutoff == null) {
      return room.getMoveInDate();
    }
    boolean filledByCounterpartAfterCutoff =
        roomActions.get().stream()
            .filter(RoomViewService::filledMoveInDate)
            .anyMatch(
                entry -> entry.actorSide() != mine.getSide() && entry.createdAt().isAfter(cutoff));
    return filledByCounterpartAfterCutoff ? null : room.getMoveInDate();
  }

  /** 처음 부를 때 한 번만 읽는다. 한 요청 안의 지역 값으로만 쓰므로 스레드 안전하지 않아도 된다. */
  private static <T> Supplier<T> once(Supplier<T> source) {
    return new Supplier<>() {
      private T value;

      @Override
      public T get() {
        if (value == null) {
          value = source.get();
        }
        return value;
      }
    };
  }

  private static boolean filledMoveInDate(ActionEntry entry) {
    return entry.type() == ActionType.START_INSPECTION
        && entry.payload().get(RoomMoveInDates.FILLED_PAYLOAD_KEY) != null;
  }

  private static RoomSummary summary(
      RoomRecord room, List<Party> seatsOfRoom, Map<String, Region> regionByCode, UUID memberId) {
    RoomSeats seats = new RoomSeats(room, seatsOfRoom);
    Party mine = seats.seatOf(memberId);
    RoomGate gate = JpaRoomGateReader.memberGate(seats, mine);
    return new RoomSummary(
        room.getId(),
        room.getAlias(),
        RoomRegion.of(regionOf(regionByCode, room.getRegionCode())),
        room.getStatus(),
        mine.getSide(),
        seats.counterpartOf(mine).getStatus(),
        gate.joinedAway(),
        NextStep.of(gate),
        room.getCreatedAt());
  }

  private RoomRegion region(String code) {
    return RoomRegion.of(
        regions
            .findById(code)
            .orElseThrow(() -> new IllegalStateException("코드표에 없는 법정동이에요: " + code)));
  }

  private static Region regionOf(Map<String, Region> regionByCode, String code) {
    Region region = regionByCode.get(code);
    if (region == null) {
      // room_record.region_code는 region을 가리키는 FK라 생길 수 없다
      throw new IllegalStateException("코드표에 없는 법정동이에요: " + code);
    }
    return region;
  }

  private static UUID parseCursor(String cursor) {
    try {
      return UUID.fromString(cursor);
    } catch (IllegalArgumentException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
  }

  private static Map<ActionType, String> actionNames() {
    Map<ActionType, String> names = new LinkedHashMap<>();
    names.put(ActionType.REGISTER, "repair-cases"); // 하자 등록(POST /api/rooms/{id}/repair-cases)
    names.put(
        ActionType.START_INSPECTION, "inspections"); // 입주 점검 시작만(POST /api/rooms/{id}/inspections)
    // 부위 바꾸기(POST /api/rooms/{id}/parts, .../{partId}/hide·show·toggle, #456).
    // 네 행동(ADD_PART·HIDE_PART·SHOW_PART·TOGGLE_PART)은 호실 단위 허용 값이 같아 ADD_PART로 판단한다.
    // 부위마다의 거절(이미 그 상태 등)은 부위 목록 값으로 화면이 정한다.
    names.put(ActionType.ADD_PART, "parts");
    return names;
  }

  /** 호실 단위 거절 밖의 도메인 규칙. 실제 요청과 같은 판단이다(decisions 2026-11-24). 규칙이 없는 행동은 참이다. */
  /**
   * 상대 초대({@value #INVITE})와 번호 고쳐 다시 초대({@value #COUNTERPART_PHONE}, #430). 실제 요청과 같은 판단이다:
   * pipeline 거절(정산 완료·합류 전 기록·공유 중단)이 없고, 호실을 만든 측이, 거주 중에, 대상 자리일 때({@link PartyTransitions}). 초대는
   * 비어 있음·번호만 자리, 번호 고치기는 초대됨·거절됨 자리라 둘은 함께 나오지 않는다. 내 인증 번호·수신 거부는 넣은 번호를 봐야 해서 요청 때 본다.
   */
  static List<String> inviteActions(RoomRecord room, Party mine, Party counterpart, RoomGate gate) {
    if (mine.getSide() != room.getCreatedBySide() || room.getStatus() != RoomStatus.LIVING) {
      return List.of();
    }
    if (PartyTransitions.invitable(counterpart.getStatus())
        && gate.rejection(ActionType.INVITE).isEmpty()) {
      return List.of(INVITE);
    }
    if (PartyTransitions.reinvitable(counterpart.getStatus())
        && gate.rejection(ActionType.CHANGE_INVITE_PHONE).isEmpty()) {
      return List.of(COUNTERPART_PHONE);
    }
    return List.of();
  }

  private boolean allowedByDomain(ActionType type, UUID roomRecordId, Party mine) {
    return type != ActionType.START_INSPECTION
        || inspectionStarts.canStartMoveIn(roomRecordId, mine.getSide());
  }
}
