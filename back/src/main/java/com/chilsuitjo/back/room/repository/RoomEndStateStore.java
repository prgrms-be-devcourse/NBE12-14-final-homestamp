package com.chilsuitjo.back.room.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionFollowUps;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.LinkInvalidReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestUnconfirmed;
import com.chilsuitjo.back.notification.dto.SoloCheck;
import com.chilsuitjo.back.notification.dto.SoloQuery;
import com.chilsuitjo.back.notification.rule.CloseAllScope;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.RoomEndNotices;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.notification.service.WaitService;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.RoomState;
import com.chilsuitjo.back.room.rule.RoomTransitions;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 거주 종료 행동({@code MOVE_OUT}·{@code REQUEST_END}·{@code CONFIRM_END}·{@code REJECT_END}, 06 ROOM-9)의
 * 호실 상태를 읽고 쓴다({@code StateStore}, 09 2장). 규칙은 검사하지 않는다(규칙은 {@code RoomTransitions}에만).
 *
 * <p>{@code load}는 pipeline이 호실을 잠근 뒤에 불리므로 여기서 읽은 요청·자리 상태는 최신이다(09 3-1 "계약"). 혼자 진행 판단은 room이 하지
 * 않고 {@code WaitService.canGoSoloDirectly}가 한다(03 1-1 "함수 하나").
 *
 * <p><b>거주 종료가 되는 트랜잭션</b>(이사했어요, 거주 종료 요청 확인, 거주 종료 요청 미확인 뒤 적용 {@link #applyUnconfirmed})에서 같이 하는
 * 일:
 *
 * <ol>
 *   <li>호실을 거주 종료로(종료 시각, 정산 자동 마감 기한)
 *   <li>그 호실의 초대 링크 무효({@code RESIDENCE_ENDED}, 03 C, ROOM-9a)
 *   <li>열려 있던 거주 종료 요청은 "거주 종료로 닫힘"(세입자가 요청에 답하지 않고 [이사했어요]를 누른 경우, #113 D 제안). 확인으로 끝나면 먼저 답함이라 닫을
 *       것이 없다
 *   <li>{@code closeAll(ROOM_ENDED)}: 하자 확인·진행 상황 묻기·상황 변화 확인은 열린 것, 종료 확인은 기다림만(#370 B-1, #398)
 *   <li>양쪽 거주 종료 안내 알림({@code RoomEndNotices}, 03 A 204, #821). 받는 사람이 요청했다가 닫힌 건수는 알림 목록이 읽을 때 센다
 * </ol>
 *
 * <p><b>아직 하지 않는 것</b>(#415): 거주 종료 요청 문자(NOTI-1), 퇴거 점검 마침의 거주 종료(INSP-3), 닫힌 요청의 보내지 않은 문자
 * 취소(#100). 미확인 뒤 적용은 만들었지만 미확인 작업자의 켠 종류에 거주 종료 요청이 없어 운영에서는 돌지 않는다(#370 A-10 (4)).
 */
@Component
public class RoomEndStateStore implements StateStore<RoomState> {

  /**
   * 혼자 거주 종료한 {@code MOVE_OUT}의 혼자 진행 이유(05 2-3 payload, {@code CLOSE_ALONE}과 같은 키). 집주인 측이 바로 거주
   * 종료했거나, 거주 종료 요청이 미확인이 되어 서버가 적용했을 때({@code UNCONFIRMED}) 있다.
   */
  public static final String SOLO_REASON = RoomTransitions.SOLO_REASON;

  private static final Set<RequestStatus> OPEN =
      EnumSet.of(RequestStatus.WAITING, RequestStatus.UNCONFIRMED);

  /** 거주 종료 요청에 답할 수 있는 세입자 자리(03 B "예외 둘": 공유를 그만둔 세입자도 다시 공유하지 않고 답한다). */
  private static final Set<PartyStatus> ANSWERING =
      EnumSet.of(PartyStatus.CONNECTED, PartyStatus.SHARING_STOPPED);

  private final RoomRecordRepository rooms;
  private final PartyRepository parties;
  private final WaitService waits;
  private final WaitQuery waitQuery;
  private final InviteLinks inviteLinks;
  private final ActionRequestContext requestContext;
  private final ActionFollowUps followUps;
  private final RoomTransitions transitions;
  private final Duration autocloseAfter;
  private final RoomEndNotices notices;

  public RoomEndStateStore(
      RoomRecordRepository rooms,
      PartyRepository parties,
      WaitService waits,
      WaitQuery waitQuery,
      InviteLinks inviteLinks,
      ActionRequestContext requestContext,
      ActionFollowUps followUps,
      RoomTransitions transitions,
      @Value("${app.settlement.autoclose-after:90d}") Duration autocloseAfter,
      RoomEndNotices notices) {
    if (autocloseAfter.isNegative() || autocloseAfter.isZero()) {
      throw new IllegalArgumentException("app.settlement.autoclose-after는 0보다 커야 해요");
    }
    this.rooms = rooms;
    this.parties = parties;
    this.waits = waits;
    this.waitQuery = waitQuery;
    this.inviteLinks = inviteLinks;
    this.requestContext = requestContext;
    this.followUps = followUps;
    this.transitions = transitions;
    this.autocloseAfter = autocloseAfter;
    this.notices = notices;
  }

  @Override
  public RoomState load(ActionCommand command) {
    return read(command.roomRecordId(), command.actor().side());
  }

  /**
   * 이 측이 본 거주 종료 상태. {@link #load}와 같은 값이고, 호실 상세의 {@code availableActions}(06 4-0 "서버의 같은 함수")도
   * 이것으로 계산한다. 잠그지 않고 읽으므로 상태를 바꾸는 판단에는 쓰지 않는다.
   */
  public RoomState read(UUID roomRecordId, PartySide side) {
    RoomRecord room = room(roomRecordId);
    boolean endRequestOpen =
        waitQuery
            .latest(RequestKind.END_REQUEST, RequestTarget.roomRecord(roomRecordId))
            .filter(view -> view.requestedBySide() == PartySide.LANDLORD)
            .filter(view -> OPEN.contains(view.status()))
            .isPresent();
    boolean tenantAnswers =
        parties.findByRoomRecordId(roomRecordId).stream()
            .filter(party -> party.getSide() == PartySide.TENANT)
            .map(Party::getStatus)
            .anyMatch(ANSWERING::contains);
    Boolean landlordEndsAlone = side == PartySide.LANDLORD ? soloEnd(roomRecordId).allowed() : null;
    return new RoomState(room.getStatus(), side, endRequestOpen, tenantAnswers, landlordEndsAlone);
  }

  @Override
  public SavedState save(ActionCommand command, RoomState next) {
    UUID roomRecordId = command.roomRecordId();
    RequestTarget roomTarget = RequestTarget.roomRecord(roomRecordId);
    return switch (command.type()) {
      case MOVE_OUT -> {
        if (command.actor().isSystem()) {
          // 서버 거주 종료는 미확인 뒤 적용의 딸린 행동으로만 남는다(applyUnconfirmed). 단계로 오면 부르는 쪽 버그다
          throw new IllegalStateException("서버 MOVE_OUT은 단계로 남기지 않아요: " + roomRecordId);
        }
        SavedState saved = SavedState.unchanged();
        if (command.actor().side() == PartySide.LANDLORD) {
          // 잠근 뒤 다시 묻고 그 이유를 행동 기록에 남긴다(canGoSoloDirectly "실행할 때 다시 부른다")
          SoloCheck solo = soloEnd(roomRecordId);
          if (!solo.allowed()) {
            throw new IllegalStateException("잠근 뒤 혼자 거주 종료 판단이 바뀌었어요: " + roomRecordId);
          }
          saved = saved.withPayload(SOLO_REASON, solo.reason().name());
        }
        end(roomRecordId);
        yield saved;
      }
      case REQUEST_END -> {
        waits.open(
            new OpenRequestCommand(
                roomRecordId, RequestKind.END_REQUEST, roomTarget, PartySide.LANDLORD));
        yield SavedState.unchanged();
      }
      case CONFIRM_END -> {
        waits.answered(roomTarget, RequestKind.END_REQUEST, PartySide.TENANT);
        end(roomRecordId);
        yield SavedState.unchanged();
      }
      case REJECT_END -> {
        waits.answered(roomTarget, RequestKind.END_REQUEST, PartySide.TENANT);
        yield SavedState.unchanged();
      }
      default -> throw new IllegalArgumentException("거주 종료 행동이 아니에요: " + command.type());
    };
  }

  /**
   * 집주인 측 거주 종료 요청이 미확인이 되어 거주 종료를 적용한다(03 A "응답이 없으면 미확인 뒤 적용", 06 ROOM-9d, #370 A-10). 미확인 작업자의
   * {@code MARK_UNCONFIRMED} 단계 {@code save} 안에서 동기로 도는 room 리스너만 부른다. 호실은 그 단계가 이미 잠갔다.
   *
   * <p>잠근 뒤 확인(#370 A-10 답의 "리스너가 확인하는 것"). 하나라도 다르면 기록이 어긋난 것이라 {@link IllegalStateException}이고
   * 미확인 전환·행동·알림까지 모두 되돌아간다(다음 작업자 실행에서 다시 시도):
   *
   * <ul>
   *   <li>이벤트가 이 호실을 가리키는 거주 종료 요청이고 집주인 측이 요청했다
   *   <li>이 호실의 가장 최근 거주 종료 요청이 집주인 측이고 지금 미확인이다. 열린 요청이 있으면 새 요청을 열 수 없고({@code canRequestEnd}) 같은
   *       트랜잭션의 동기 이벤트라, 가장 최근 요청이 곧 이벤트의 요청이다(#370 7239572950)
   *   <li>규칙({@link RoomTransitions}의 서버 {@code MOVE_OUT}): 거주 중이고 열린 거주 종료 요청이 있다
   * </ul>
   *
   * <p>그 뒤 다른 거주 종료와 같은 일(클래스 설명의 1~4)을 하고, 딸린 서버 행동 {@code MOVE_OUT}(payload {@code solo_reason =
   * UNCONFIRMED}·{@code responseRequestId})을 남긴다. 거주 종료 시각은 작업자 처리 시각({@code at()})이고 저장된 미확인 기한과는
   * 다르다. 요청은 {@code ROOM_ENDED}로 닫힌다(A-10 (3): "확인 없이 적용"은 요청 상태가 아니라 이 payload로 읽는다).
   */
  public void applyUnconfirmed(RequestUnconfirmed event) {
    UUID roomRecordId = event.roomRecordId();
    RequestTarget roomTarget = RequestTarget.roomRecord(roomRecordId);
    if (event.kind() != RequestKind.END_REQUEST
        || !roomTarget.equals(event.target())
        || event.requestedBySide() != PartySide.LANDLORD) {
      throw new IllegalStateException("이 호실의 집주인 측 거주 종료 요청이 아니에요: " + event.responseRequestId());
    }
    boolean latestUnconfirmed =
        waitQuery
            .latest(RequestKind.END_REQUEST, roomTarget)
            .filter(view -> view.requestedBySide() == PartySide.LANDLORD)
            .filter(view -> view.status() == RequestStatus.UNCONFIRMED)
            .isPresent();
    if (!latestUnconfirmed) {
      throw new IllegalStateException(
          "가장 최근 거주 종료 요청이 방금 미확인이 된 요청이 아니에요: " + event.responseRequestId());
    }
    Map<String, Object> payload =
        Map.of(
            SOLO_REASON,
            RoomTransitions.UNCONFIRMED,
            RoomTransitions.RESPONSE_REQUEST_ID,
            event.responseRequestId().toString());
    RoomState now = read(roomRecordId, null);
    ActionEntry preview =
        new ActionEntry(
            null,
            roomRecordId,
            0,
            ActionType.MOVE_OUT,
            null,
            Actor.server().key(),
            null,
            null,
            null,
            null,
            null,
            null,
            payload,
            requestContext.at());
    try {
      transitions.apply(now, preview); // 규칙은 RoomTransitions에만. 다시 계산(Replay)과 같은 전이다
    } catch (BusinessException e) {
      throw new IllegalStateException("거주 중이 아니거나 열린 거주 종료 요청이 없어요: " + roomRecordId, e);
    }
    end(roomRecordId);
    followUps.add(
        Actor.server(), ActionType.MOVE_OUT, ActionTarget.roomRecord(roomRecordId), payload);
  }

  /** 거주 종료가 되는 트랜잭션에서 같이 하는 일(클래스 설명의 1~4). 시각은 행동 기록과 같은 {@code at()}이다. */
  private void end(UUID roomRecordId) {
    room(roomRecordId).end(requestContext.at(), autocloseAfter);
    rooms.flush();
    inviteLinks.invalidateInvites(roomRecordId, LinkInvalidReason.RESIDENCE_ENDED);
    waits.close(
        RequestTarget.roomRecord(roomRecordId), RequestKind.END_REQUEST, ClosedReason.ROOM_ENDED);
    waits.closeAll(roomRecordId, ClosedReason.ROOM_ENDED, CloseAllScope.roomEndedKinds());
    // 닫은 뒤에 남긴다. 닫힌 건수는 알림 목록을 읽을 때 이 닫기(ROOM_ENDED)로 센다(#821)
    notices.residenceEnded(roomRecordId);
  }

  /**
   * 집주인 측이 요청 없이 바로 거주 종료할 수 있나. 판단은 D의 {@code SoloRule}이다. 거주 종료 요청은 상대 공유 중단을 이유로 쓰지 않아서(03 1-1
   * ④) 지금 열리는 이유는 상대 없음·연결 전(03 A "이사함 기록")과 상대 탈퇴(03 6-4)로, 모두 성립 시각이 없다. 성립 시각이 있는 이유가 오면 "그 뒤 상대
   * 행동" 확인을 room이 하지 않으므로 열지 않는다.
   *
   * <p>세입자 자리가 거절이면 {@code SoloRule}이 열지 않고(03 1-1의 이유가 아님) 거주 종료 요청도 보낼 수 없어 {@code
   * INVALID_STATE}다.
   */
  private SoloCheck soloEnd(UUID roomRecordId) {
    SoloCheck check =
        waits.canGoSoloDirectly(
            new SoloQuery(
                roomRecordId,
                RequestKind.END_REQUEST,
                RequestTarget.roomRecord(roomRecordId),
                PartySide.LANDLORD));
    return check.allowed() && check.since() == null ? check : SoloCheck.notYet(null);
  }

  private RoomRecord room(UUID roomRecordId) {
    return rooms
        .findById(roomRecordId)
        .orElseThrow(() -> new IllegalStateException("잠근 호실이 없어요: " + roomRecordId));
  }
}
