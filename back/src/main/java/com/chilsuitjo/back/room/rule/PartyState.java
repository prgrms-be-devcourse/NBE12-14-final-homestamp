package com.chilsuitjo.back.room.rule;

import java.util.Objects;

/**
 * {@link PartyTransitions}가 다루는 상대 자리 하나의 상태(03 B "당사자 연결"). 규칙이 Repository를 부르지 않도록 판단에 필요한 사실을
 * {@code StateStore.load}가 잠근 뒤 읽어 담는다(09 3-1 "계약").
 *
 * <p><b>요청할 때만 아는 값</b>({@code byCreatorSide}·{@code living}·{@code selfInvite}·{@code
 * phoneMatches}·{@code alreadyInRoom}·{@code optedOut}·{@code currentInvite}): 호실 단계·인증 번호·수신 거부처럼
 * 행동 기록 밖의 사실이라 {@code load}가 그때 읽어 채운다. 행동 기록만으로 다시 계산할 때({@code Replay.fold}, REP-10)는 알 수 없어
 * {@code null}이고, 그때는 검사하지 않는다(기록된 행동은 그때 서버가 이미 확인했다). {@code RepairState}·{@code
 * InspectionState}와 같은 방식이다.
 *
 * @param status 자리 상태
 * @param byCreatorSide 행동하는 회원이 호실을 만든 측인지({@code room_record.created_by_side}). 초대만 본다. 재계산이면 null
 * @param living 호실이 거주 중인지. 초대만 본다(거주 종료 뒤 초대는 {@code INVALID_STATE}, #82·#163 3-1). 재계산이면 null
 * @param selfInvite 초대할 번호가 행동하는 회원의 인증 번호와 같은지. 초대만 본다(06 ROOM-4a). 재계산이면 null
 * @param phoneMatches 이 자리의 초대 번호가 행동하는 회원의 인증 번호와 같은지. 연결·거절만 본다(06 ROOM-5a·5b). 재계산이면 null
 * @param alreadyInRoom 행동하는 회원이 이 호실의 다른 자리에 이미 있는지. 연결·거절만 본다(한 호실에 한 회원은 한 자리, 05 {@code
 *     uq_party_room_member}·불변식 13). 재계산이거나 보지 않는 행동이면 null
 * @param optedOut 초대할 번호가 수신 거부 목록에 있는지({@code SmsOptOuts}, 03 K "수신 중단"). 초대만 본다(06 4-3 {@code
 *     PHONE_OPTED_OUT}). 재계산이거나 보지 않는 행동이면 null
 * @param currentInvite 받은 초대에 답한 요청이 지금 초대 회차의 것인지({@code party.invite_id}, #437). 연결·거절만 본다(X → Y
 *     → X로 다시 초대했을 때 예전 초대 화면의 늦은 요청을 막음, #370 ①). 재계산이거나 보지 않는 행동이면 null
 * @param counterpartStatus 상대 자리 상태. 공유 그만두기·다시 공유하기만 본다(그만두기는 보여 줄 상대가 있을 때만, 다시 공유는 상대가 탈퇴하지 않았을
 *     때만, {@code PartyTransitions}). 재계산이거나 보지 않는 행동이면 null
 * @param previewOutdated 다시 공유 요청이 미리보기에서 본 내 기록 수가 지금과 다른지(06 CONS-3h). 다시 공유하기만 본다. 재계산이거나 보지 않는
 *     행동이면 null
 */
public record PartyState(
    PartyStatus status,
    Boolean byCreatorSide,
    Boolean living,
    Boolean selfInvite,
    Boolean phoneMatches,
    Boolean alreadyInRoom,
    Boolean optedOut,
    Boolean currentInvite,
    PartyStatus counterpartStatus,
    Boolean previewOutdated) {

  public PartyState {
    Objects.requireNonNull(status, "status");
  }

  /** {@code counterpartStatus}를 보지 않는 행동(연결·거절 등)의 상태. */
  public PartyState(
      PartyStatus status,
      Boolean byCreatorSide,
      Boolean living,
      Boolean selfInvite,
      Boolean phoneMatches,
      Boolean alreadyInRoom,
      Boolean optedOut,
      Boolean currentInvite) {
    this(
        status,
        byCreatorSide,
        living,
        selfInvite,
        phoneMatches,
        alreadyInRoom,
        optedOut,
        currentInvite,
        null,
        null);
  }

  /** 공유 그만두기·다시 공유하기의 상태: 내 자리 상태와 상대 자리 상태만 본다. */
  public static PartyState ofSharing(PartyStatus status, PartyStatus counterpartStatus) {
    return new PartyState(
        status,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        Objects.requireNonNull(counterpartStatus),
        null);
  }

  /**
   * 다시 공유하기의 상태: 내 자리 상태, 상대 자리 상태, 미리보기 뒤 내 기록이 바뀌었는지(CONS-3h). 내 자리가 공유 중단이 아니어서 세지 않았으면 {@code
   * previewOutdated}는 null.
   */
  public static PartyState ofResuming(
      PartyStatus status, PartyStatus counterpartStatus, Boolean previewOutdated) {
    return new PartyState(
        status,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        Objects.requireNonNull(counterpartStatus),
        previewOutdated);
  }

  /** {@code currentInvite}를 보지 않는 행동(초대·번호 고치기)의 상태. */
  public PartyState(
      PartyStatus status,
      Boolean byCreatorSide,
      Boolean living,
      Boolean selfInvite,
      Boolean phoneMatches,
      Boolean alreadyInRoom,
      Boolean optedOut) {
    this(status, byCreatorSide, living, selfInvite, phoneMatches, alreadyInRoom, optedOut, null);
  }

  /** {@code optedOut}·{@code currentInvite}를 보지 않는 상태. */
  public PartyState(
      PartyStatus status,
      Boolean byCreatorSide,
      Boolean living,
      Boolean selfInvite,
      Boolean phoneMatches,
      Boolean alreadyInRoom) {
    this(status, byCreatorSide, living, selfInvite, phoneMatches, alreadyInRoom, null, null);
  }

  /** {@code alreadyInRoom}·{@code optedOut}·{@code currentInvite}를 보지 않는 상태(재계산의 처음 등). */
  public PartyState(
      PartyStatus status,
      Boolean byCreatorSide,
      Boolean living,
      Boolean selfInvite,
      Boolean phoneMatches) {
    this(status, byCreatorSide, living, selfInvite, phoneMatches, null, null, null);
  }
}
