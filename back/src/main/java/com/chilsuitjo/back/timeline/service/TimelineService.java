package com.chilsuitjo.back.timeline.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionPhotos;
import com.chilsuitjo.back.action.rule.ActionVisibility;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.action.service.SupplementReader;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.photo.dto.ErasedPhoto;
import com.chilsuitjo.back.photo.service.WithdrawalErasedPhotos;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.service.RoomAccessService;
import com.chilsuitjo.back.timeline.dto.RoomTimeline;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 호실 경과(06 REP-11). 행동 기록을 내려받기(DL-1)와 같은 보이는 범위({@link ActionVisibility}, 03 3-1)로 걸러 시간순으로 준다. 지운
 * 사진은 {@code ERASE_PHOTO} 행동에서 읽고, 탈퇴로 지운 지불 증빙만은 행동이 없어 사진 창구({@link WithdrawalErasedPhotos})에서
 * 읽는다(내려받기와 같음, 06 KEEP-4b, #775 5번).
 *
 * <p>통지 상태(보낸 측에만, 03 K "보낸 사람에게")는 아직 넣지 않는다. 통지 행({@code notice})을 읽는 창구가 {@code notification}에
 * 없고, 서버 행동(재통지 등)은 측이 없어 보낸 측을 행동에서 알 수 없다. 창구가 생기면 칸을 더한다.
 */
@Service
@RequiredArgsConstructor
public class TimelineService {

  private final RoomAccessService access;
  private final CounterpartReader parties;
  private final ActionReader actions;
  private final SupplementReader supplements;
  private final WithdrawalErasedPhotos withdrawalErased;

  /** 그 호실 회원의 경과. 당사자가 아니면 {@code NOT_FOUND}다(ROOM-2a). 거주 종료·정산 완료·공유를 그만둔 뒤에도 본다. */
  @Transactional(readOnly = true)
  public RoomTimeline timeline(UUID roomRecordId, UUID memberId) {
    RoomAccess viewer = access.require(roomRecordId, memberId);
    RoomParties room = parties.read(roomRecordId, viewer.side());
    ActionVisibility.Cutoff cutoff =
        ActionVisibility.cutoff(
            room.mine().sharingStoppedAt(),
            room.counterpart().sharingStoppedAt(),
            room.counterpart().withdrawn(),
            room.departedCutoff());
    List<ActionEntry> all = actions.findByRoom(roomRecordId);
    // 지운 사진은 기준 시각 뒤에 지웠어도 고정 표시다(불변식 16). 그래서 걸러지기 전 전체에서 찾는다
    Map<UUID, ActionPhotos.Erased> erased = ActionPhotos.erased(all);
    // 탈퇴로 지운 지불 증빙은 ERASE_PHOTO가 없어 공개 상태에서 읽는다. 이미 지운 사진은 탈퇴가 건드리지 않아 두 곳이 겹치지 않는다
    Map<UUID, ErasedPhoto> withdrawn = withdrawalErased.of(roomRecordId);
    // 보충 행동의 reason은 그때 덧붙인 설명이다(06 4-3, #728)
    SupplementReader.Descriptions descriptions = supplements.descriptions(roomRecordId);
    List<RoomTimeline.Item> items =
        ActionVisibility.select(all, viewer.side(), cutoff).stream()
            .map(entry -> item(entry, erased, withdrawn, descriptions))
            .toList();
    return new RoomTimeline(viewer.side(), cutoff.shared(), items);
  }

  private static RoomTimeline.Item item(
      ActionEntry entry,
      Map<UUID, ActionPhotos.Erased> erased,
      Map<UUID, ErasedPhoto> withdrawn,
      SupplementReader.Descriptions descriptions) {
    List<RoomTimeline.Photo> photos =
        ActionPhotos.attached(entry).stream()
            .map(p ->
                new RoomTimeline.Photo(
                    p.photoId(), trace(erased.get(p.photoId()), withdrawn.get(p.photoId()))))
            .toList();
    return new RoomTimeline.Item(
        entry.id(),
        entry.createdAt(),
        entry.type(),
        entry.actorSide(),
        target(entry),
        descriptions.reasonOf(entry),
        ActionPhotos.payloadWithoutPhotos(entry),
        photos);
  }

  private static RoomTimeline.Erased trace(ActionPhotos.Erased erased, ErasedPhoto withdrawn) {
    if (erased == null) {
      return withdrawn == null
          ? null
          : new RoomTimeline.Erased(
              withdrawn.side(), withdrawn.at(), RoomTimeline.EraseReason.WITHDRAWAL);
    }
    // 사유는 ERASE_PHOTO 행동 주체로 정한다: 운영이면 다른 사람의 요청, 아니면 올린 측의 개인정보(내려받기와 같음, #691)
    RoomTimeline.EraseReason reason =
        erased.byOperator()
            ? RoomTimeline.EraseReason.THIRD_PARTY
            : RoomTimeline.EraseReason.PRIVACY;
    return new RoomTimeline.Erased(erased.side(), erased.at(), reason);
  }

  private static RoomTimeline.Target target(ActionEntry entry) {
    if (entry.target() == null || entry.target().kind() == TargetKind.ROOM_RECORD) {
      return null;
    }
    return new RoomTimeline.Target(entry.target().kind(), entry.target().id());
  }
}
