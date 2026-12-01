package com.chilsuitjo.back.room.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.correction.service.CorrectionCloser;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.LinkInvalidReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.member.service.MemberQueryService;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.CloseAllScope;
import com.chilsuitjo.back.notification.service.ConnectionFollowUp;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.InviteRequestLinker;
import com.chilsuitjo.back.notification.service.SharingNotices;
import com.chilsuitjo.back.notification.service.SmsCancellation;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.WaitService;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.rule.PartyState;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.ResumePreview;
import com.chilsuitjo.back.room.rule.RoomStatus;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 상대 자리({@code state.party})를 읽고 쓴다({@code StateStore}, 09 2장 {@code repository/}). 규칙은 검사하지
 * 않는다(규칙은 {@code PartyTransitions}에만).
 *
 * <p>{@code load}는 pipeline이 호실을 잠근 뒤에 불리므로 여기서 읽은 호실 상태·자리 상태·인증 번호는 최신이다(09 3-1 "계약"). 번호는 비교에만
 * 쓰고 {@code PartyState}·행동 payload·로그에 넣지 않는다(04 "개인정보 로그").
 */
@Component
@RequiredArgsConstructor
public class PartyStateStore {

  private final PartyRepository parties;
  private final RoomRecordRepository rooms;
  private final MemberQueryService members;
  private final InviteLinks inviteLinks;
  private final InviteRequestLinker inviteRequests;
  private final SmsOptOuts smsOptOuts;
  private final SmsCancellation smsCancellation;
  private final WaitService waits;
  private final CorrectionCloser corrections;
  private final ConnectionFollowUp connectionFollowUp;
  private final SharingNotices sharingNotices;
  private final ActionRequestContext requestContext;
  private final ActionReader actionReader;

  /**
   * 초대({@code INVITE})의 저장 방법. 자리를 초대됨으로 바꾸고, 같은 트랜잭션에서 초대 링크를 만들고 초대 문자와 점검 확인 요청을 넣는다(06 ROOM-4c,
   * #236 {@code InviteLinks}, #399 {@code InviteRequestLinker}). 초대할 번호가 수신 거부 목록에 있는지는 {@code
   * load}에서 {@code SmsOptOuts}로 읽고 규칙({@code PartyTransitions})이 {@code PHONE_OPTED_OUT}으로 막는다(#163
   * 1-3, #330).
   *
   * @param phone 새로 넣은 번호(정규화된 번호). 비었으면 {@code null}이고 번호만 자리의 저장한 번호로 초대한다({@link #invitePhone})
   * @param record 기록 링크면 그 기록(지금은 점검만), 호실 초대 화면이면 {@code null}
   */
  public StateStore<PartyState> inviting(String phone, RequestTarget record) {
    return new Inviting(phone, record);
  }

  /**
   * 초대에 쓸 번호(03 B "상대 초대하기": 번호가 없으면 이때 입력). 새 번호가 있으면 그 번호(번호만 자리의 저장한 번호를 덮어씀, decisions
   * 2026-11-27), 없으면 번호만 자리에 저장한 번호다. 둘 다 없으면 {@code null}이다(비어 있음 자리, 또는 초대할 수 없는 자리).
   */
  private static String invitePhone(Party party, String requested) {
    if (requested != null) {
      return requested;
    }
    return party.getStatus() == PartyStatus.NUMBER_ONLY
        ? party.invitePhoneForSending().orElse(null)
        : null;
  }

  /**
   * 번호 고쳐 다시 초대({@code CHANGE_INVITE_PHONE}, 06 4-3 {@code counterpart-phone}, ROOM-4·LINK-4,
   * #437)의 저장 방법. 저장 순서는 #163 7170158423 합의대로다: 그 자리의 초대 링크를 무효({@code REINVITED}) → 그 링크의 보내지 않은
   * 문자 취소 → 자리를 새 번호로 초대됨(초대 회차도 새로) → 새 초대 링크 → 초대 문자. 이미 열려 있던 응답 요청은 닫지 않는다(새 통지·기한은 #370 T-2).
   *
   * @param phone 새 번호(정규화된 번호)
   */
  public StateStore<PartyState> changingPhone(String phone) {
    return new ChangingPhone(phone);
  }

  /**
   * 연결({@code CONNECT}, 06 ROOM-5a)의 저장 방법. 자리를 연결됨으로 바꾸고(초대 번호는 지움), 호실에 상대가 처음 연결한 시각을 남기고, 그 자리로
   * 보낸 초대 링크를 모두 무효로 한다({@code CONNECTED}, 03 C, #236 {@code InviteLinks}). 그다음 연결 뒤에 이어지는 일(초대한 쪽
   * 알림 등)을 {@code ConnectionFollowUp}에 넘긴다(#532 (가)).
   *
   * @param inviteId 요청이 보낸 초대 회차 ID(#437). 지금 회차와 다르면 규칙이 {@code INVALID_STATE}로 막는다
   */
  public StateStore<PartyState> connecting(UUID inviteId) {
    return new Connecting(inviteId);
  }

  /**
   * 거절({@code REJECT_INVITE}, "제 집이 아니에요")의 저장 방법(06 ROOM-5b, #436). 같은 트랜잭션에서 초대한 측(거절된 자리의 반대 측)이
   * 보낸 열린 요청(기다림·미확인)을 모든 종류 닫고, 그 호실의 확인 전 고친 내용도 닫고, 그 자리의 초대 링크를 무효로 하고, 그 링크의 보내지 않은 문자를 취소한 뒤
   * 자리를 거절됨으로 바꾼다. 이유는 모두 {@code INVITE_REJECTED}다(#392 Q2, #478 (나), decisions 2026-11-29).
   *
   * @param inviteId 요청이 보낸 초대 회차 ID(#437). 지금 회차와 다르면 규칙이 {@code INVALID_STATE}로 막는다
   */
  public StateStore<PartyState> rejecting(UUID inviteId) {
    return new Rejecting(inviteId);
  }

  /**
   * 공유 그만두기({@code STOP_SHARING}, 03 B, 06 CONS-3)의 저장 방법. 대상은 호실이고, 자리는 행동하는 회원 자신의 자리다(회원 ID로
   * 찾음). 한 {@code save}에서 같은 행동 시각({@code requestContext.at()})으로 다음을 한다(#370 ①, #314 A).
   *
   * <ol>
   *   <li>내 자리를 공유 중단으로, 그만둔 시각을 남김
   *   <li>이번에 확인 요청이 닫힐 기록의 기다리는 고친 내용을 공유 중단으로 닫음({@code
   *       CorrectionCloser.closeWaitingAskedInRoom}, 03 G). 요청 없이 남은 고친 내용은 그대로 둔다. 어느 요청이 닫힐지 보려고
   *       {@code closeAll}보다 먼저 부른다
   *   <li>{@code closeAll(SHARING_STOPPED, CloseAllScope.sharingStoppedKinds())}: 거주 종료 요청을 뺀 기다림,
   *       진행 상황 묻기는 미확인까지(#370 Q4, #578)
   *   <li>상대 자리로 보낸 초대 링크를 {@code SHARING_STOPPED}로 무효로 하고(03 C), 그 링크가 담긴 보내지 않은 문자를 취소
   *   <li>그만둔 사람에게 결과 알림, 연결된 상대에게 상대 알림({@code SharingNotices.sharingStopped}, 03 B·6-2, #314
   *       7308035785)
   * </ol>
   *
   * <p>하나라도 던지면 행동·자리·요청·고친 내용·링크·문자·알림이 함께 되돌아간다(pipeline 트랜잭션). 결과 알림은 건수를 담지 않는다(#116, #314
   * 7308035785 1번).
   */
  public StateStore<PartyState> stopping() {
    return new Stopping();
  }

  /**
   * 다시 공유하기({@code RESUME_SHARING}, 03 B, 06 CONS-3c)의 저장 방법. 자리는 행동하는 회원 자신의 자리다. 닫힌 확인 요청·링크는
   * 되살리지 않는다. 그만둔 동안의 기록에 확인 요청을 열고(CONS-3m, {@link Resuming} 참고), 연결된 상대에게 하루 묶음 알림을 남긴다({@code
   * SharingNotices.sharingResumed}).
   *
   * @param seenRecordCount 미리보기에서 본 내 기록 수({@link ResumePreview#recordCount}). 잠근 뒤 다시 세어 다르면 규칙이
   *     {@code VERSION_CONFLICT}로 막는다(CONS-3h)
   */
  public StateStore<PartyState> resuming(int seenRecordCount) {
    return new Resuming(seenRecordCount);
  }

  /**
   * 초대받은 회원의 자리 상태. 행동하는 회원의 인증 번호가 이 자리의 초대 번호와 같은지 본다(06 ROOM-5a·5b). 인증 번호가 없으면 다르다. 그 회원이 이 호실의
   * 다른 자리에 이미 있는지도 본다(불변식 13, 연결·거절 모두). 보낸 초대 회차가 지금 회차인지도 본다(#437).
   */
  private PartyState inviteeState(ActionCommand command, UUID inviteId) {
    Party party = row(command);
    UUID memberId = command.actor().memberId();
    boolean phoneMatches = members.verifiedPhone(memberId).map(party::isInvitedPhone).orElse(false);
    boolean alreadyInRoom =
        parties.findByRoomRecordId(command.roomRecordId()).stream()
            .anyMatch(seat -> memberId.equals(seat.getMemberId()));
    return new PartyState(
        party.getStatus(),
        null,
        null,
        null,
        phoneMatches,
        alreadyInRoom,
        null,
        party.isCurrentInvite(inviteId));
  }

  private Party row(ActionCommand command) {
    ActionTarget target = command.target();
    if (target == null || target.kind() != TargetKind.PARTY) {
      throw new IllegalArgumentException("자리가 아닌 대상이에요: " + target);
    }
    return parties
        .findById(target.id())
        .filter(party -> party.getRoomRecordId().equals(command.roomRecordId()))
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
  }

  private RoomRecord room(ActionCommand command) {
    return rooms
        .findById(command.roomRecordId())
        .orElseThrow(() -> new IllegalStateException("잠근 호실이 없어요: " + command.roomRecordId()));
  }

  private final class Inviting implements StateStore<PartyState> {

    private final String phone;
    private final RequestTarget record;

    private Inviting(String phone, RequestTarget record) {
      this.phone = phone;
      this.record = record;
    }

    /**
     * 만든 측인지는 행동하는 회원의 측(pipeline이 잠금에서 채움)과 {@code created_by_side}로 보고, 대상 자리가 그 반대편인지도 함께 본다. 내
     * 번호인지는 행동하는 회원의 인증 번호와 비교한다(06 ROOM-4a). 인증 번호가 없으면 내 번호가 아니다. 수신 거부는 호실을 잠근 뒤 같은 트랜잭션에서 읽고,
     * 조회 실패는 잡지 않고 올린다("거부 없음"으로 바꾸지 않음, {@code SmsOptOuts}). 문자 보내기 직전 다시 확인하는 것은 D 몫이다(#163).
     *
     * <p>번호는 {@link #invitePhone}으로 정한다. 비어 있음 자리에 번호가 없으면 {@code VALIDATION_FAILED}다. 초대할 수 없는
     * 자리(초대됨·연결됨 등)는 번호가 없어도 규칙이 {@code INVALID_STATE}로 막도록 번호 검사를 비워 둔다.
     */
    @Override
    public PartyState load(ActionCommand command) {
      Party party = row(command);
      RoomRecord room = room(command);
      boolean byCreatorSide =
          command.actor().side() == room.getCreatedBySide()
              && party.getSide() != room.getCreatedBySide();
      boolean living = room.getStatus() == RoomStatus.LIVING;
      String invitePhone = invitePhone(party, phone);
      if (invitePhone == null) {
        if (party.getStatus() == PartyStatus.EMPTY) {
          throw new BusinessException(ErrorCode.VALIDATION_FAILED);
        }
        return new PartyState(party.getStatus(), byCreatorSide, living, null, null, null, null);
      }
      boolean selfInvite =
          members.verifiedPhone(command.actor().memberId()).map(invitePhone::equals).orElse(false);
      return new PartyState(
          party.getStatus(),
          byCreatorSide,
          living,
          selfInvite,
          null,
          null,
          smsOptOuts.isOptedOut(invitePhone));
    }

    /**
     * 자리 → 링크 → 문자·확인 요청 순서로 한 트랜잭션에 넣는다. 하나라도 실패하면 행동·자리도 함께 되돌아간다(06 ROOM-4c).
     *
     * <p>초대 문자는 room이 넣지 않고 {@code InviteRequestLinker.onInvite}가 넣는다(#399, #317 합의
     * 7211945235·7212382869). 받는 자리가 답할 확인 요청 상태 점검이 있으면 같은 점검 초대는 초대 문자 한 통에 그 요청을 붙이고, 다른 점검은 그
     * 점검 링크로 요청 통지를 따로 넣는다(같은 점검에 문자가 두 통 가지 않음).
     *
     * <p>기록 링크의 기록이 이 호실의 것인지는 room이 점검을 읽을 수 없어(09 3장 {@code room ← 모두}) {@code InviteLinks}가 본다.
     * 없거나 다른 호실의 기록이면 {@code NOT_FOUND}를 던지고(#280), 잡지 않고 올려 pipeline이 트랜잭션째 되돌린다.
     */
    @Override
    public SavedState save(ActionCommand command, PartyState next) {
      Party party = row(command);
      party.invite(invitePhone(party, phone));
      parties.flush();
      UUID memberId = command.actor().memberId();
      UUID linkId =
          inviteLinks.issueInvite(command.roomRecordId(), party.getId(), record, memberId);
      inviteRequests.onInvite(command.roomRecordId(), party.getId(), record, linkId, memberId);
      return SavedState.unchanged();
    }
  }

  /**
   * 만든 측·거주 중은 초대와 같이 본다. 새 번호가 지금 초대 번호와 같으면 입력 오류라 {@code VALIDATION_FAILED}로 막는다. 만든 측·거주
   * 중·초대됨·거절됨 자리일 때만 본다(그 밖은 규칙이 {@code INVALID_STATE}로 먼저 막아, 권한 확인 전에 번호가 같은지 알리지 않음). 내 번호·수신
   * 거부는 초대와 같이 잠근 뒤 읽는다.
   */
  private final class ChangingPhone implements StateStore<PartyState> {

    private final String phone;

    private ChangingPhone(String phone) {
      this.phone = phone;
    }

    @Override
    public PartyState load(ActionCommand command) {
      Party party = row(command);
      RoomRecord room = room(command);
      boolean byCreatorSide =
          command.actor().side() == room.getCreatedBySide()
              && party.getSide() != room.getCreatedBySide();
      boolean living = room.getStatus() == RoomStatus.LIVING;
      boolean reinvitable =
          party.getStatus() == PartyStatus.INVITED || party.getStatus() == PartyStatus.REJECTED;
      if (byCreatorSide && living && reinvitable && party.isInvitedPhone(phone)) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED);
      }
      boolean selfInvite =
          members.verifiedPhone(command.actor().memberId()).map(phone::equals).orElse(false);
      return new PartyState(
          party.getStatus(),
          byCreatorSide,
          living,
          selfInvite,
          null,
          null,
          smsOptOuts.isOptedOut(phone));
    }

    /** 하나라도 실패하면 행동·자리·링크·문자가 함께 되돌아간다(pipeline 트랜잭션). */
    @Override
    public SavedState save(ActionCommand command, PartyState next) {
      Party party = row(command);
      UUID roomRecordId = command.roomRecordId();
      List<UUID> oldLinks =
          inviteLinks.invalidateInvites(roomRecordId, party.getId(), LinkInvalidReason.REINVITED);
      smsCancellation.cancelPendingSms(roomRecordId, oldLinks);
      party.reinvite(phone);
      parties.flush();
      UUID memberId = command.actor().memberId();
      UUID linkId = inviteLinks.issueInvite(roomRecordId, party.getId(), null, memberId);
      inviteRequests.onInvite(roomRecordId, party.getId(), null, linkId, memberId);
      return SavedState.unchanged();
    }
  }

  private final class Connecting implements StateStore<PartyState> {

    private final UUID inviteId;

    private Connecting(UUID inviteId) {
      this.inviteId = inviteId;
    }

    @Override
    public PartyState load(ActionCommand command) {
      return inviteeState(command, inviteId);
    }

    /**
     * 자리 → 호실 → 링크 → 연결 후속 순서로 한 트랜잭션에 넣는다. 시각은 행동 기록과 같은 {@code at()}이다.
     *
     * <p>연결 후속({@code ConnectionFollowUp.onConnected})은 연결한 자리를 {@code flush}하고 링크를 무효로 한 뒤 한 번
     * 부른다(#532 7267940155, #614). 알릴지(초대한 측 탈퇴 등)는 포트가 정하고 room은 조건 없이 부른다. 시각은 넘기지 않는다(포트가 같은
     * {@code requestContext.at()}을 읽음). 포트가 던지면 잡지 않고 올려 행동·자리·호실·링크가 함께 되돌아간다(pipeline 트랜잭션). 같은
     * 키로 다시 온 연결은 pipeline이 처음 결과를 돌려주고, 다른 키는 자리가 이미 연결됨이라 규칙이 막아 이 저장까지 오지 않으므로 포트도 다시 불리지 않는다.
     *
     * <p>먼저 연결하는 회원 행을 공유 잠금하고 활동 중인지 다시 본다({@link MemberQueryService#holdActive}, #424). 같은 회원의
     * 탈퇴가 진행 중이면 그 탈퇴가 끝날 때까지 기다렸다가 {@code LOGIN_REQUIRED}로 거절된다(탈퇴한 회원의 남은 토큰과 같음). 이 잠금을 먼저 잡았으면
     * 탈퇴가 이 연결이 끝나기를 기다렸다가 새 자리를 보고 다시 시도한다({@code WithdrawService}). 잠금 순서는 둘 다 호실 → 회원 행이다.
     */
    @Override
    public SavedState save(ActionCommand command, PartyState next) {
      if (!members.holdActive(command.actor().memberId())) {
        throw new BusinessException(ErrorCode.LOGIN_REQUIRED);
      }
      Party party = row(command);
      RoomRecord room = room(command);
      party.connect(command.actor().memberId(), requestContext.at());
      room.markCounterpartConnected(requestContext.at());
      parties.flush();
      inviteLinks.invalidateInvites(
          command.roomRecordId(), party.getId(), LinkInvalidReason.CONNECTED);
      connectionFollowUp.onConnected(command.roomRecordId(), party.getId());
      return SavedState.unchanged();
    }
  }

  private final class Rejecting implements StateStore<PartyState> {

    private final UUID inviteId;

    private Rejecting(UUID inviteId) {
      this.inviteId = inviteId;
    }

    @Override
    public PartyState load(ActionCommand command) {
      return inviteeState(command, inviteId);
    }

    /**
     * 번호 고치기({@code ChangingPhone})처럼 자리 상태를 마지막에 바꾼다. 앞의 네 호출은 자리 상태를 읽지 않아 순서를 바꿔도 결과가 같다(#478).
     * 고친 내용 확인 요청({@code CORRECTION_CONFIRM})은 요청 닫기가, 고친 내용 행은 {@code CorrectionCloser}가 닫는다. 호실
     * 전체를 닫아도 거절한 측은 연결 전이라 고친 내용을 남겼을 수 없어 초대한 측 것만 닫힌다. 하나라도 실패하면 행동·자리·요청·고친 내용·링크·문자가 함께
     * 되돌아간다(pipeline 트랜잭션).
     */
    @Override
    public SavedState save(ActionCommand command, PartyState next) {
      Party party = row(command);
      UUID roomRecordId = command.roomRecordId();
      waits.closeRequestedBy(roomRecordId, opposite(party.getSide()), ClosedReason.INVITE_REJECTED);
      corrections.closeAllInRoom(roomRecordId, ClosedReason.INVITE_REJECTED);
      List<UUID> links =
          inviteLinks.invalidateInvites(
              roomRecordId, party.getId(), LinkInvalidReason.INVITE_REJECTED);
      smsCancellation.cancelPendingSms(roomRecordId, links);
      party.reject();
      return SavedState.unchanged();
    }
  }

  private final class Stopping implements StateStore<PartyState> {

    /** 내 자리 상태와 상대 자리 상태(보여 줄 상대가 없는 자리면 규칙이 {@code INVALID_STATE}로 막음). */
    @Override
    public PartyState load(ActionCommand command) {
      return sharingState(command);
    }

    @Override
    public SavedState save(ActionCommand command, PartyState next) {
      UUID roomRecordId = command.roomRecordId();
      Party mine = mySeat(command);
      mine.stopSharing(requestContext.at());
      parties.flush();
      // 고친 내용은 이번에 닫힐 요청을 보고 고르므로 요청을 닫기 전에 닫는다
      corrections.closeWaitingAskedInRoom(roomRecordId, ClosedReason.SHARING_STOPPED);
      waits.closeAll(
          roomRecordId, ClosedReason.SHARING_STOPPED, CloseAllScope.sharingStoppedKinds());
      Party counterpart = seatOf(roomRecordId, opposite(mine.getSide()));
      List<UUID> links =
          inviteLinks.invalidateInvites(
              roomRecordId, counterpart.getId(), LinkInvalidReason.SHARING_STOPPED);
      smsCancellation.cancelPendingSms(roomRecordId, links);
      sharingNotices.sharingStopped(roomRecordId, mine.getId());
      return SavedState.unchanged();
    }
  }

  /**
   * 다시 공유를 시작하는 회원 자신의 자리를 공유 중단 → 연결됨으로 바꾸고 그만둔 시각을 비운다. 공유 동의({@code SHARE_CONSENT})는 같은 묶음의 기록
   * 행동이 남긴다({@code SharingService.resume}).
   *
   * <p><b>CONS-3m 자리</b>: 그만둔 동안 요청 없이 남은 기록에 확인 요청을 여는 일(다시 공유한 사람에게는 늦춘 첫 통지, 남아 있던 사람에게는 평소 통지,
   * 03 1-4·06 CONS-3j~3m)은 이 {@code save} 안, 자리를 바꾸고 {@code flush}한 <b>뒤</b> 같은 트랜잭션에서 부른다.
   *
   * <ul>
   *   <li>순서: 자리가 아직 공유 중단이면 요청 열기 검사({@code canOpen}·{@code canAsk})가 "상대 공유 중단"으로 거절한다. 그래서 연결됨을
   *       먼저 DB에 내보낸다
   *   <li>부를 것: D 메서드 {@code ConnectionFollowUp.onResharing(roomRecordId, resumedPartyId)} 하나(#471
   *       7298952277 4번, 개발 B). 그 안에서 #651 고친 내용·#703 수리 건·#692 돈 포트를 받는 측 둘 다로 부르고 {@code canAsk}와
   *       그 건·종류의 마지막 요청으로 걸러 연다. 호실 단계({@code canOpen})도 부르는 쪽이 본다(#698 B 리뷰 6124121172)
   *   <li>그만둔 시각: DB 칸은 비운다(06 4장 ⑤ "S 비움". 남기면 보이는 범위가 계속 고정되어 CONS-3c가 깨짐). 수리 건·고친 내용 판정은 이 시각을
   *       쓰지 않는다. 돈 포트({@code MoneyAwaitingConfirm.of}의 {@code stoppedAt})가 제안 판정에 그만둔 시각을 계속 쓰기로
   *       하면(#471 C 답 대기) 비우기 전에 {@code getSharingStoppedAt()}을 읽어 {@code onResharing}에 넘긴다. 요청 이력
   *       기준으로 바뀌면 넘기지 않는다
   *   <li>같은 트랜잭션이라 다시 공유와 요청 열기가 함께 되돌아가고, 같은 키의 재시도는 pipeline이 처음 결과를 돌려준다(CONS-3m)
   * </ul>
   *
   * <p>그 호출이 들어오기 전에는 이 저장을 부르는 HTTP 입구를 열지 않는다.
   */
  private final class Resuming implements StateStore<PartyState> {

    private final int seenRecordCount;

    private Resuming(int seenRecordCount) {
      this.seenRecordCount = seenRecordCount;
    }

    /**
     * 내 자리 상태, 상대 자리 상태(탈퇴했으면 규칙이 {@code INVALID_STATE}로 막음, CONS-3p), 미리보기 뒤 내 기록이 바뀌었는지(CONS-3h).
     * 호실을 잠근 뒤라 미리보기와 다시 공유 사이에 남긴 기록도 센다. 내 자리가 공유 중단이 아니면(같은 키의 재시도로 이미 연결됨 등) 세지 않는다. 공유 중단인데
     * 그만둔 시각이 없으면 미리보기와 같이 {@code IllegalStateException}이다({@link Party#requireSharingStoppedAt}).
     */
    @Override
    public PartyState load(ActionCommand command) {
      Party mine = mySeat(command);
      Party counterpart = seatOf(command.roomRecordId(), opposite(mine.getSide()));
      Boolean outdated = null;
      if (mine.getStatus() == PartyStatus.SHARING_STOPPED) {
        ResumePreview now =
            ResumePreview.count(
                actionReader.findByRoom(command.roomRecordId()),
                mine.getSide(),
                mine.requireSharingStoppedAt());
        outdated = now.recordCount() != seenRecordCount;
      }
      return PartyState.ofResuming(mine.getStatus(), counterpart.getStatus(), outdated);
    }

    @Override
    public SavedState save(ActionCommand command, PartyState next) {
      Party mine = mySeat(command);
      mine.resumeSharing();
      parties.flush();
      // CONS-3m: 그만둔 동안 요청 없이 남은 수리 건·고친 내용·점검·지불의 확인 요청을 같은 트랜잭션에서 연다(위 설명, 제안은 C 답 뒤)
      connectionFollowUp.onResharing(command.roomRecordId(), mine.getId());
      sharingNotices.sharingResumed(command.roomRecordId(), mine.getId());
      return SavedState.unchanged();
    }
  }

  /** 공유 그만두기의 상태: 내 자리 상태와 상대 자리 상태. */
  private PartyState sharingState(ActionCommand command) {
    Party mine = mySeat(command);
    Party counterpart = seatOf(command.roomRecordId(), opposite(mine.getSide()));
    return PartyState.ofSharing(mine.getStatus(), counterpart.getStatus());
  }

  /**
   * 행동하는 회원의 자리. 측이 아니라 회원 ID로 찾는다: 같은 키로 다시 온 요청은 pipeline이 측을 채우기 전에 {@code load}를 부른다. 한 호실에 한
   * 회원은 한 자리다(불변식 13). 잠금에서 이 호실 회원인지 이미 봤으므로 없으면 버그다.
   */
  private Party mySeat(ActionCommand command) {
    UUID memberId = command.actor().memberId();
    return parties.findByRoomRecordId(command.roomRecordId()).stream()
        .filter(party -> memberId.equals(party.getMemberId()))
        .findFirst()
        .orElseThrow(
            () -> new IllegalStateException("행동하는 회원의 자리가 없어요: " + command.roomRecordId()));
  }

  private Party seatOf(UUID roomRecordId, PartySide side) {
    return parties.findByRoomRecordId(roomRecordId).stream()
        .filter(party -> party.getSide() == side)
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("호실 자리가 없어요: " + roomRecordId + " " + side));
  }

  private static PartySide opposite(PartySide side) {
    return side == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
  }
}
