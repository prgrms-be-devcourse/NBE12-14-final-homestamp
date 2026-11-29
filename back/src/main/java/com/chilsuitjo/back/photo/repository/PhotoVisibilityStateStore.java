package com.chilsuitjo.back.photo.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.photo.entity.Photo;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.rule.PhotoVisibilityTransitions.State;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 호실을 잠근 뒤 사진 공개 상태를 읽고, 행동 기록과 같은 트랜잭션에서 갱신한다. */
@Component
@RequiredArgsConstructor
public class PhotoVisibilityStateStore implements StateStore<State> {

  private final PhotoRepository photos;
  private final PhotoVisibilityRepository visibilities;
  private final RoomAccessService access;
  private final CounterpartReader parties;
  private final InAppNotifier notifications;

  @Override
  public State load(ActionCommand command) {
    UUID photoId = command.target().id();
    Photo photo =
        photos
            .findByIdAndRoomRecordId(photoId, command.roomRecordId())
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    PhotoVisibility state = visibility(photoId);
    var viewer = access.require(command.roomRecordId(), command.actor().memberId());
    return new State(
        photo.getUploadedBySide(),
        state.getReleasedAt(),
        viewer.sharingStoppedAt(),
        state.getErasedAt() != null,
        state.presentation());
  }

  @Override
  public SavedState save(ActionCommand command, State next) {
    UUID photoId = command.target().id();
    visibility(photoId).changePresentation(next.presentation());
    if (command.type() == ActionType.MARK_PHOTO_WRONG && next.releasedAt() != null) {
      notifyCounterpart(command, photoId);
    }
    return SavedState.unchanged();
  }

  private PhotoVisibility visibility(UUID photoId) {
    return visibilities
        .findById(photoId)
        .orElseThrow(() -> new IllegalStateException("사진 공개 상태가 없어요: " + photoId));
  }

  private void notifyCounterpart(ActionCommand command, UUID photoId) {
    RoomParties room = parties.read(command.roomRecordId(), command.actor().side());
    PartyFacts counterpart = room.counterpart();
    if (counterpart.presence() == PartyPresence.CONNECTED
        && counterpart.memberId() != null
        && !room.mySharingStoppedApplies()
        && !room.counterpartSharingStoppedApplies()) {
      notifications.notify(
          new InfoCommand(
              counterpart.memberId(),
              command.roomRecordId(),
              InAppTopic.PHOTO_MARKED_WRONG,
              RequestTarget.of(TargetKind.PHOTO, photoId)));
    }
  }
}
