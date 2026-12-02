package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.LinkInvalidReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.CounterpartWithdrawalNotices;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.SmsCancellation;
import com.chilsuitjo.back.notification.service.WaitService;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.RoomRecordRepository;
import com.chilsuitjo.back.room.repository.WithdrawalPurgeTargets;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.WithdrawalFate;
import com.chilsuitjo.back.room.rule.WithdrawalReveal;
import com.chilsuitjo.back.room.rule.WithdrawalUnseen;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴에서 호실 쪽 일(03 B "탈퇴", 06 KEEP-4). 그 회원이 앉아 있는 자리(연결됨·공유 중단)를 탈퇴함으로 바꾼다. 회원 가림·토큰 폐기와 같은 트랜잭션에서
 * auth {@code WithdrawService}가 부른다.
 *
 * <p><b>행동 기록을 남기지 않는다.</b> 탈퇴는 회원 변경(신원 칸 예외)이라 행동이 아니다(05 2-3 "계정(호실 밖)"). 그래서 pipeline의 행동 시각
 * 창구({@code ActionRequestContext})가 열려 있지 않다. 그래서 열린 요청 닫기·발급 링크 무효·보내지 않은 문자 취소는 D가 둔 시각을 받는
 * 입구(#435)를 탈퇴 시각으로 부른다({@link #leave}).
 *
 * <p><b>잠금 순서</b>(#424 D 제안): 호실(ID 순) → 탈퇴자 회원 행(쓰기) → 남은 회원 행({@code FOR SHARE}, {@link #leave}의
 * 상대 탈퇴 알림) → 리프레시 토큰. 연결처럼 호실을 먼저 잠그는 흐름과 같은 방향이다. 그래서 두 단계로 나눈다.
 *
 * <ol>
 *   <li>{@link #lockRoomsOf}: 회원을 잠그기 전에 자리 목록을 읽고 그 호실을 ID 순으로 잠근다
 *   <li>(부르는 쪽이 회원 행을 잠근다)
 *   <li>{@link #leave}: 회원을 잠근 뒤 자리 목록을 다시 읽는다. 첫 단계 뒤 같은 회원의 연결이 먼저 커밋돼 잠그지 않은 호실이 보이면, 지금 잠그면 순서가
 *       깨지므로 아무것도 바꾸지 않고 거짓을 돌려준다. 부르는 쪽은 트랜잭션을 되돌리고 처음부터 다시 한다. 회원 행을 잡은 뒤에 시작하는 연결은 회원 행 공유 잠금에서
 *       기다렸다가 탈퇴한 회원으로 거절되므로({@code MemberQueryService.holdActive}) 다시 읽은 목록은 더 늘지 않는다
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class RoomWithdrawalService {

  private final PartyRepository parties;
  private final RoomRecordRepository rooms;
  private final WithdrawalRooms withdrawalRooms;
  private final WaitService waits;
  private final InviteLinks inviteLinks;
  private final SmsCancellation smsCancellation;
  private final List<ShownOnWithdrawal> shownOnWithdrawal;
  private final WithdrawalPaymentEvidence paymentEvidence;
  private final CounterpartWithdrawalNotices withdrawalNotices;
  private final ActionReader actionReader;
  private final List<WithdrawalDrafts> withdrawalDrafts;
  private final WithdrawalPurgeTargets purgeTargets;

  /**
   * 이 회원이 앉아 있는 호실을 ID 순으로 잠그고 그 ID를 돌려준다. 회원 행을 잠그기 전에 부른다. 범위는 탈퇴 전 안내와 같은 {@link
   * WithdrawalRooms#occupiedRoomIds}다(#461).
   *
   * @return 잠근 호실 ID(오름차순)
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<UUID> lockRoomsOf(UUID memberId) {
    List<UUID> roomIds = withdrawalRooms.occupiedRoomIds(memberId);
    for (UUID roomId : roomIds) {
      rooms.findByIdForUpdate(roomId).orElseThrow();
    }
    return roomIds;
  }

  /**
   * 잠근 호실의 이 회원 자리를 모두 탈퇴함으로 바꾸고, 그 호실마다 같은 탈퇴 시각으로 차례로 한다(#424 합의, #435 계약). 공유를 그만둔 시각은 지우지
   * 않는다({@link Party#withdraw}). 회원 행을 잠근 뒤 부른다.
   *
   * <p>자리를 바꾸기 전에, 상대가 지금 공유를 그만둔 호실이면 모든 {@link ShownOnWithdrawal}로 그동안 탈퇴자가 만든 기록의 공개 시각을
   * 채운다(#580, 탈퇴 삭제 ①보다 먼저).
   *
   * <ol>
   *   <li>열린 확인 요청을 양방향·모든 종류 닫는다({@code COUNTERPART_WITHDRAWN})
   *   <li>이 회원이 그 호실에서 발급한 초대·정산 초대 링크를 무효로 한다({@code ISSUER_WITHDRAWN})
   *   <li>2가 돌려준 링크가 담긴 보내지 않은({@code PENDING}) 문자를 취소한다
   *   <li>공동 기록({@link WithdrawalFate#SHARED})이면 탈퇴하는 측이 올린 지불 증빙 사진의 파일을 지운다({@link
   *       WithdrawalPaymentEvidence}, 06 KEEP-4b, 03 6-4, #775 5번). 사진 카드와 지불은 남고 "탈퇴로 지운 사진"이 된다.
   *       나중에 다시 처리하는 경로가 없어 이 트랜잭션에서만 한다. 혼자 쓴 호실·양쪽 다 탈퇴한 호실은 삭제 작업이 사진째 지우므로 부르지 않는다
   *   <li>남은 사람에게 상대 탈퇴 서비스 안 알림을 남긴다({@link CounterpartWithdrawalNotices}, 06 KEEP-4b, #601).
   *       받을지(연결된 회원인지·탈퇴 중인지)는 알림 쪽이 본다. 이때 남은 회원 행을 {@code FOR SHARE}로 잠근다({@code
   *       ActiveRecipients.holdActive}): 잠금 순서는 호실 → 탈퇴자 회원 행(쓰기, 부르는 쪽) → 남은 회원 행이다. 같은 호실의 두 사람이
   *       동시에 탈퇴해도 호실 잠금에서 차례가 정해지고, 뒤에 온 쪽은 남은 사람이 이미 탈퇴함이라 알림을 만들지 않는다. 남은 사람이 공유를 그만둔 동안 탈퇴자가 남긴
   *       기록이 이제 보이면 {@code revealed}를 참으로 넘긴다({@link WithdrawalReveal}, 03 6-4 "이제 보여요", #314
   *       7308035785). 자리를 바꾸기 전 두 자리의 공유 중단 시각으로 판단한다
   *   <li>삭제 대상 목록에 넣는다({@link #addPurgeTargets}, 05 2-10 "목록은 탈퇴 트랜잭션에서 확정", #775 1번). 지우는 것은 삭제
   *       작업({@code --purge-withdrawals})이 나중에 한다
   * </ol>
   *
   * <p>모두 실패를 숨기지 않으므로 하나라도 던지면 탈퇴 전체가 되돌아간다.
   *
   * <p><b>공유를 그만둔 적 있는 호실</b>(#314 (라), decisions 2026-11-30): 상태 행은 다시 계산하지 않는다. 그만둔 사람은 공동 상태를 바꿀
   * 수 없어(03 B) 뺄 것이 없다. 탈퇴자 자신의 지금 {@code sharing_stopped_at} 뒤 기록은 탈퇴 기준 시각({@code
   * RoomParties.departedCutoff()}, #579)으로 남은 사람에게 계속 보이지 않고, 상대가 그만둔 동안 탈퇴자가 남긴 기록은 위 공개 시각 채우기로
   * 공동 기록으로 남는다. 자리를 바꿀 때 {@code sharing_stopped_at}은 지우지 않는다(그 값이 탈퇴 기준 시각이다).
   *
   * <p>상대가 연결된 적 없는 호실(06 KEEP-4a)도 같은 방법으로 자리만 바꾼다. 그 호실은 받은 초대·연결에서 빠지고({@code
   * InvitationQueryService}, {@code JpaRoomGateReader#lockAndReadAsInvitee}) 통째 삭제는 삭제 작업이 목록을 보고
   * 한다(#775).
   *
   * @param locked {@link #lockRoomsOf}가 잠근 호실
   * @param at 탈퇴 시각(회원 {@code withdrawn_at}과 같은 값)
   * @return 바꿨으면 참. 잠그지 않은 호실에 이 회원 자리가 새로 보이면 아무것도 바꾸지 않고 거짓(부르는 쪽이 되돌리고 다시 함)
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean leave(UUID memberId, Collection<UUID> locked, Instant at) {
    Objects.requireNonNull(memberId, "memberId");
    Objects.requireNonNull(at, "at");
    List<UUID> now = withdrawalRooms.occupiedRoomIds(memberId);
    if (!locked.containsAll(now)) {
      return false;
    }
    Map<UUID, List<Party>> seats = new LinkedHashMap<>();
    for (UUID roomId : now) {
      seats.put(roomId, parties.findByRoomRecordId(roomId));
    }
    // "이제 보여요"는 자리를 바꾸기 전 두 자리의 공유 중단 시각으로 판단한다(위 4)
    Map<UUID, Boolean> revealed = new LinkedHashMap<>();
    seats.forEach(
        (roomId, ofRoom) -> revealed.put(roomId, revealsRecords(roomId, ofRoom, memberId)));
    // 운명은 자리를 바꾸기 전에 본다(WithdrawalFate, 탈퇴 전 안내와 같은 판단). 상대 자리가 없는 호실도 거절하지 않는다
    Map<UUID, WithdrawalFate> fates = new LinkedHashMap<>();
    seats.forEach((roomId, ofRoom) -> fates.put(roomId, fateOf(roomId, ofRoom, memberId)));
    // 자리를 바꾸기 전에, 탈퇴 삭제 ①보다 먼저 공개 시각을 채운다(#580)
    seats.forEach((roomId, ofRoom) ->
        revealingSeat(ofRoom, memberId)
            .ifPresent(withdrawer ->
                shownOnWithdrawal.forEach(each ->
                    each.markShownOnWithdrawal(
                        roomId, withdrawer.getSide(), withdrawer.getSharingStoppedAt(), at))));
    seats.values().stream()
        .flatMap(List::stream)
        .filter(party -> memberId.equals(party.getMemberId()))
        .filter(Party::isOccupied)
        .forEach(Party::withdraw);
    parties.flush();
    for (UUID roomId : now) {
      waits.closeAll(
          roomId, ClosedReason.COUNTERPART_WITHDRAWN, EnumSet.allOf(RequestKind.class), at);
      List<UUID> links =
          inviteLinks.invalidateIssuedBy(roomId, memberId, LinkInvalidReason.ISSUER_WITHDRAWN, at);
      smsCancellation.cancelPendingSmsOnWithdrawal(roomId, links);
      if (fates.get(roomId) == WithdrawalFate.SHARED) {
        paymentEvidence.eraseOnWithdrawal(roomId, withdrawerSide(seats.get(roomId), memberId), at);
      }
      withdrawalNotices.counterpartWithdrew(
          roomId, withdrawerSide(seats.get(roomId), memberId), revealed.get(roomId));
      Party withdrawer = withdrawerSeat(seats.get(roomId), memberId);
      addPurgeTargets(
          memberId,
          roomId,
          fates.get(roomId),
          withdrawer.getSide(),
          withdrawer.getSharingStoppedAt(),
          at);
    }
    return true;
  }

  /**
   * 이 호실의 남은 사람이 지금 공유를 그만둔 채이고 그동안 탈퇴자가 남긴 기록이 이 탈퇴로 보이게 되나({@link WithdrawalReveal}). 남은 자리가 공유
   * 중단이 아니면 행동을 읽지 않는다.
   */
  private boolean revealsRecords(UUID roomId, List<Party> ofRoom, UUID memberId) {
    Optional<Party> withdrawer = revealingSeat(ofRoom, memberId);
    if (withdrawer.isEmpty()) {
      return false;
    }
    Party leaving = withdrawer.get();
    Party remaining =
        ofRoom.stream()
            .filter(party -> party.getSide() != leaving.getSide())
            .findFirst()
            .orElseThrow();
    return WithdrawalReveal.revealed(
        actionReader.findByRoom(roomId),
        leaving.getSide(),
        leaving.getSharingStoppedAt(),
        remaining.getSharingStoppedAt());
  }

  /**
   * 이 호실에서 지울 것을 목록에 넣는다. 혼자 쓴 호실·양쪽 다 탈퇴한 호실은 호실 한 줄({@code ROOM_RECORD}), 공동 기록은 탈퇴하는 측의 보인 적 없는
   * 머리마다 한 줄(초안 ①). 공동 기록은 {@link ShownOnWithdrawal}이 이미 보이게 될 머리를 채운 뒤라 남은 것만 고른다.
   *
   * <p>탈퇴자가 지금 공유를 그만둔 채면 그 뒤에 남긴 행동도 행동마다 한 줄({@code ACTION}, 부분 삭제 ②, #775 4번)로 넣는다. 고르는 것은 탈퇴 전
   * 안내와 같은 판단 규칙 {@link WithdrawalUnseen} 하나다: {@link WithdrawalUnseen#partialItems}(전에 보인 수리 건에 남긴
   * 진행 상황·사진 추가, 지운 사진이 붙은 것은 뺌)와 {@link WithdrawalUnseen#livingConfirmations}(거주 확인). ① 대상 수리 건은
   * 규칙에 넘겨 ②가 그 건의 행동을 고르지 않게 한다(①이 건째로 지우거나 남김). 지울지는 삭제 작업이 V43 함수로 다시 확인한다.
   *
   * <p>stoppedAt 탈퇴자의 지금 공유 중단 시각. 공유 중이면 null(② 없음)
   */
  void addPurgeTargets(
      UUID memberId,
      UUID roomId,
      WithdrawalFate fate,
      PartySide side,
      Instant stoppedAt,
      Instant at) {
    if (fate != WithdrawalFate.SHARED) {
      purgeTargets.add(memberId, roomId, TargetKind.ROOM_RECORD, roomId, at);
      return;
    }
    Set<UUID> draftCases = new HashSet<>();
    for (WithdrawalDrafts drafts : withdrawalDrafts) {
      for (UUID id : drafts.draftsOf(roomId, side)) {
        purgeTargets.add(memberId, roomId, drafts.kind(), id, at);
        if (drafts.kind() == TargetKind.REPAIR_CASE) {
          draftCases.add(id);
        }
      }
    }
    if (stoppedAt == null) {
      return;
    }
    WithdrawalUnseen unseen =
        WithdrawalUnseen.of(actionReader.findByRoom(roomId), side, stoppedAt, draftCases);
    for (List<ActionEntry> actions : List.of(unseen.partialItems(), unseen.livingConfirmations())) {
      actions.forEach(entry -> purgeTargets.addAction(memberId, roomId, entry.id(), at));
    }
  }

  private WithdrawalFate fateOf(UUID roomId, List<Party> ofRoom, UUID memberId) {
    RoomRecord room = rooms.findById(roomId).orElseThrow();
    PartySide mine = withdrawerSide(ofRoom, memberId);
    PartyStatus counterpart =
        ofRoom.stream()
            .filter(party -> party.getSide() != mine)
            .map(Party::getStatus)
            .findFirst()
            .orElse(null);
    return WithdrawalFate.of(
        room.isJoinedAway(), room.getCounterpartFirstConnectedAt() != null, counterpart);
  }

  /** 이 호실에서 탈퇴하는 회원의 자리 행. {@link #leave}는 그 회원이 앉아 있는 호실만 돌므로 늘 있다. */
  private static Party withdrawerSeat(List<Party> ofRoom, UUID memberId) {
    return ofRoom.stream()
        .filter(party -> memberId.equals(party.getMemberId()))
        .findFirst()
        .orElseThrow();
  }

  /** 이 호실에서 탈퇴하는 회원의 자리. {@link #leave}는 그 회원이 앉아 있는 호실만 돌므로 늘 있다. */
  private static PartySide withdrawerSide(List<Party> ofRoom, UUID memberId) {
    return ofRoom.stream()
        .filter(party -> memberId.equals(party.getMemberId()))
        .findFirst()
        .orElseThrow()
        .getSide();
  }

  /**
   * 이 호실에서 공개 시각을 채울 탈퇴자 자리({@link ShownOnWithdrawal}): 상대 자리가 지금 공유를 그만둔 채면 탈퇴하는 자리, 아니면 없음. 상대가
   * 그만두지 않았으면 탈퇴자의 보인 적 없는 머리는 초안이고(05 2-10 ①), 상대가 그만뒀다가 다시 공유했으면 그때 이미 채워졌다(05 2-10
   * "`first_shown_at`은 실제로 보이게 된 시각에 채운다"). 탈퇴자도 그만둔 채면 그 시각({@code sharing_stopped_at})이 탈퇴 기준
   * 시각으로 구현에 간다.
   */
  static Optional<Party> revealingSeat(List<Party> ofRoom, UUID memberId) {
    Optional<Party> mine =
        ofRoom.stream()
            .filter(party -> memberId.equals(party.getMemberId()))
            .filter(Party::isOccupied)
            .findFirst();
    return mine.filter(withdrawer ->
        ofRoom.stream()
            .anyMatch(party ->
                party.getSide() != withdrawer.getSide()
                    && party.getStatus() == PartyStatus.SHARING_STOPPED));
  }
}
