package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.photo.entity.Photo;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import com.chilsuitjo.back.photo.repository.PhotoUploaderNotices;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityRepository;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityStateStore;
import com.chilsuitjo.back.photo.rule.PhotoVisibilityTransitions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사진 속 다른 사람의 지우기 요청(06 PHO-7·7a, 03 6-1 "다른 사람의 정보"). 관리자 화면 없이 운영 명령({@link
 * PhotoThirdPartyCommand})으로만 부른다.
 *
 * <ol>
 *   <li>요청을 받으면 올린 측에 알린다({@link #notifyRequested}). 요청을 받은 날은 DB에 두지 않고 팀 작업 대장에 적는다
 *   <li>올린 측이 기한 안에 지우면 지금 있는 개인정보 지우기({@code POST /api/photos/{id}/erase}) 그대로다
 *   <li>기한({@code photo.third-party.deadline}, 받은 날 0시({@code app.zone})부터)이 지나도 남아 있으면 운영 명령이 파일만
 *       지운다({@link #eraseAfterDeadline}). 같은 pipeline·아웃박스를 지나고 행동 주체는 {@code ops:<담당>}이다(OPS-3a)
 * </ol>
 */
@Service
public class PhotoThirdPartyService {

  /** GitHub 아이디 모양. {@code action.actor_key}(80자)에 {@code ops:}와 함께 들어간다. */
  private static final Pattern OPERATOR = Pattern.compile("[A-Za-z0-9-]{1,39}");

  private final PhotoRepository photos;
  private final PhotoVisibilityRepository visibilities;
  private final PhotoUploaderNotices uploaderNotices;
  private final ActionPipeline pipeline;
  private final PhotoVisibilityStateStore store;
  private final PhotoVisibilityTransitions transitions;
  private final Clock clock;
  private final Duration deadline;
  private final ZoneId zone;

  public PhotoThirdPartyService(
      PhotoRepository photos,
      PhotoVisibilityRepository visibilities,
      PhotoUploaderNotices uploaderNotices,
      ActionPipeline pipeline,
      PhotoVisibilityStateStore store,
      PhotoVisibilityTransitions transitions,
      Clock clock,
      @Value("${photo.third-party.deadline:10d}") Duration deadline,
      @Value("${app.zone}") ZoneId zone) {
    this.photos = photos;
    this.visibilities = visibilities;
    this.uploaderNotices = uploaderNotices;
    this.pipeline = pipeline;
    this.store = store;
    this.transitions = transitions;
    this.clock = clock;
    this.deadline = deadline;
    this.zone = zone;
  }

  /** 기한 뒤 지우기의 결과. {@code dueAt}은 지울 수 있게 되는 시각이다. */
  public record EraseOutcome(boolean erased, boolean replayed, Instant dueAt) {}

  /**
   * 요청을 받았다고 올린 측에 알린다({@code PHOTO_ERASE_REQUESTED}, 대상은 그 사진). 행동 기록은 남기지 않는다. 없는 사진은 {@code
   * NOT_FOUND}, 이미 지운 사진은 {@code ALREADY_ERASED}.
   *
   * @return 알림을 남겼으면 true, 받을 회원이 없거나 활동 중이 아니면 false
   */
  @Transactional
  public boolean notifyRequested(UUID photoId) {
    Photo photo =
        photos.findById(photoId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (erased(photoId)) {
      throw new BusinessException(ErrorCode.ALREADY_ERASED);
    }
    return uploaderNotices.notify(
        photo.getRoomRecordId(),
        photo.getUploadedBySide(),
        photoId,
        InAppTopic.PHOTO_ERASE_REQUESTED);
  }

  /**
   * 기한이 지났으면 파일만 지운다({@code ERASE_PHOTO}, 사유 {@code THIRD_PARTY}). 기한 전이면 아무것도 바꾸지 않고 {@code
   * erased=false}다. 멱등 키는 사진마다 하나라 같은 담당이 다시 돌리면 처음 결과를 다시 준다({@code replayed}). 없는 사진은 {@code
   * NOT_FOUND}, 이미 지운 사진(올린 측이 먼저 지움 포함)은 {@code ALREADY_ERASED}.
   *
   * @param operator 담당(GitHub 아이디). 행동 주체 {@code ops:<담당>}이 된다
   * @param requestedOn 요청을 받은 날({@code app.zone}). 팀 작업 대장에 적은 날
   */
  public EraseOutcome eraseAfterDeadline(UUID photoId, String operator, LocalDate requestedOn) {
    if (!validOperator(operator)) {
      throw new IllegalArgumentException(OPERATOR_RULE);
    }
    Instant dueAt = requestedOn.atStartOfDay(zone).toInstant().plus(deadline);
    if (clock.instant().isBefore(dueAt)) {
      return new EraseOutcome(false, false, dueAt);
    }
    UUID roomId =
        photos
            .findRoomRecordIdById(photoId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    var command =
        new ActionCommand(
            roomId,
            Actor.ops(operator),
            ActionType.ERASE_PHOTO,
            "third-party-erase:" + photoId,
            ActionTarget.photo(photoId),
            null,
            null,
            null,
            Map.of());
    var result = pipeline.execute(command, store, transitions);
    return new EraseOutcome(true, result.action().replayed(), dueAt);
  }

  static final String OPERATOR_RULE = "담당은 GitHub 아이디(영문·숫자·-, 39자 이하)로 적어 주세요";

  static boolean validOperator(String operator) {
    return operator != null && OPERATOR.matcher(operator).matches();
  }

  private boolean erased(UUID photoId) {
    return visibilities
        .findById(photoId)
        .map(PhotoVisibility::getErasedAt)
        .map(at -> true)
        .orElse(false);
  }
}
