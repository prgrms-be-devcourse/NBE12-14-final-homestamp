package com.chilsuitjo.back.photo.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.PhotoDigest;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionRequestContext;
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
import com.chilsuitjo.back.notification.service.S3DeleteOutbox;
import com.chilsuitjo.back.photo.dto.PhotoAttachCommand;
import com.chilsuitjo.back.photo.entity.Photo;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.rule.EraseReason;
import com.chilsuitjo.back.photo.rule.PhotoVisibilityTransitions.State;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 호실을 잠근 뒤 사진 공개 상태를 읽고, 행동 기록과 같은 트랜잭션에서 갱신한다. 지우기(PHO-5)는 파일 삭제 줄·가린 사본·상대 알림까지 함께 한다. */
@Component
@RequiredArgsConstructor
public class PhotoVisibilityStateStore implements StateStore<State> {

  private final PhotoRepository photos;
  private final PhotoVisibilityRepository visibilities;
  private final RoomAccessService access;
  private final CounterpartReader parties;
  private final InAppNotifier notifications;
  private final PhotoService photoService;
  private final S3DeleteOutbox fileDeletes;
  private final ActionRequestContext requestContext;
  private final PhotoUploaderNotices uploaderNotices;

  @Override
  public State load(ActionCommand command) {
    UUID photoId = command.target().id();
    Photo photo =
        photos
            .findByIdAndRoomRecordId(photoId, command.roomRecordId())
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    PhotoVisibility state = visibility(photoId);
    // 운영 명령은 회원이 아니라 보이는 범위를 따지지 않는다(PhotoVisibilityTransitions가 측 검사를 건너뜀)
    Instant counterpartCutoff =
        command.actor().isOperator()
            ? null
            : access
                .require(command.roomRecordId(), command.actor().memberId())
                .counterpartCutoff();
    return new State(
        photo.getUploadedBySide(),
        state.getReleasedAt(),
        counterpartCutoff,
        state.getErasedAt() != null,
        state.presentation());
  }

  @Override
  public SavedState save(ActionCommand command, State next) {
    return save(command, next, null);
  }

  /**
   * 지우기 요청 하나에 묶인 저장소(06 PHO-5d). {@code redactedUpload}가 있으면 원본을 지우는 같은 트랜잭션에서 가린 사본을 붙인다. 업로드 표는
   * 행동 payload에 넣지 않으려고(서명된 표가 기록에 남지 않게) 명령이 아니라 이 저장소로 넘긴다(하자 등록 {@code
   * RepairStateStore.registering}과 같은 모양).
   *
   * @param redactedUpload 가린 사본의 업로드 표. 없으면 null
   */
  public StateStore<State> erasing(String redactedUpload) {
    return new StateStore<>() {
      @Override
      public State load(ActionCommand command) {
        return PhotoVisibilityStateStore.this.load(command);
      }

      @Override
      public SavedState save(ActionCommand command, State next) {
        return PhotoVisibilityStateStore.this.save(command, next, redactedUpload);
      }
    };
  }

  private SavedState save(ActionCommand command, State next, String redactedUpload) {
    UUID photoId = command.target().id();
    if (command.type() == ActionType.ERASE_PHOTO) {
      return erase(command, next, photoId, redactedUpload);
    }
    if (redactedUpload != null) {
      throw new IllegalArgumentException("가린 사본은 지우기에만 붙여요");
    }
    visibility(photoId).changePresentation(next.presentation());
    if (command.type() == ActionType.MARK_PHOTO_WRONG && next.releasedAt() != null) {
      notifyCounterpart(
          command, InAppTopic.PHOTO_MARKED_WRONG, RequestTarget.of(TargetKind.PHOTO, photoId));
    }
    return SavedState.unchanged();
  }

  /**
   * 개인정보 사진 지우기(06 PHO-5b·5d, 불변식 16). 순서: ① 가린 사본(검사·복사가 실패하면 예외로 전체가 롤백되어 원본도 그대로) ② 지운 사실 ③ 파일
   * 삭제 줄 ④ 상대 알림(하루 묶음). 사진 카드와 지문값은 그대로 둔다. 사본의 지문은 이 행동 payload {@code photos}에 남는다.
   */
  private SavedState erase(ActionCommand command, State next, UUID photoId, String redactedUpload) {
    Instant at = requestContext.at();
    Photo photo =
        photos
            .findByIdAndRoomRecordId(photoId, command.roomRecordId())
            .orElseThrow(() -> new IllegalStateException("불러온 사진이 없어요: " + photoId));
    List<PhotoDigest> copy = List.of();
    if (redactedUpload != null) {
      copy =
          photoService.attach(
              PhotoAttachCommand.redactedCopy(
                  access.require(command.roomRecordId(), command.actor().memberId()),
                  photo.target(),
                  photo.getStage(),
                  redactedUpload,
                  at,
                  next.releasedAt() != null,
                  photoId));
    }
    if (command.actor().isOperator()) {
      return eraseOnRequest(photo, at);
    }
    visibility(photoId).erase(at, EraseReason.PRIVACY);
    fileDeletes.schedule(photo.getOriginalKey(), photo.getThumbKey(), at);
    if (next.releasedAt() != null) {
      notifyCounterpart(command, InAppTopic.PHOTO_ERASED, null);
    }
    return copy.isEmpty() ? SavedState.unchanged() : SavedState.unchanged().withPhotos(copy);
  }

  /**
   * 사진 속 다른 사람의 요청을 운영 명령으로 처리(06 PHO-7a, OPS-3a). 개인정보 지우기와 같이 지운 사실과 파일 삭제 줄을 남기고, 사유는 {@code
   * THIRD_PARTY}다. 올린 측이 지운 것이 아니라 상대에게 "상대가 지웠다"({@code PHOTO_ERASED})를 보내지 않고, 올린 측에게만 알린다.
   */
  private SavedState eraseOnRequest(Photo photo, Instant at) {
    visibility(photo.getId()).erase(at, EraseReason.THIRD_PARTY);
    fileDeletes.schedule(photo.getOriginalKey(), photo.getThumbKey(), at);
    uploaderNotices.notify(
        photo.getRoomRecordId(),
        photo.getUploadedBySide(),
        photo.getId(),
        InAppTopic.PHOTO_ERASED_ON_REQUEST);
    return SavedState.unchanged();
  }

  private PhotoVisibility visibility(UUID photoId) {
    return visibilities
        .findById(photoId)
        .orElseThrow(() -> new IllegalStateException("사진 공개 상태가 없어요: " + photoId));
  }

  /** 상대가 연결돼 있고 양쪽 다 공유 중단이 아닐 때만 알린다(PHO-9·5 같은 조건). */
  private void notifyCounterpart(ActionCommand command, InAppTopic topic, RequestTarget target) {
    RoomParties room = parties.read(command.roomRecordId(), command.actor().side());
    PartyFacts counterpart = room.counterpart();
    if (counterpart.presence() == PartyPresence.CONNECTED
        && counterpart.memberId() != null
        && !room.mySharingStoppedApplies()
        && !room.counterpartSharingStoppedApplies()) {
      notifications.notify(
          new InfoCommand(counterpart.memberId(), command.roomRecordId(), topic, target));
    }
  }
}
