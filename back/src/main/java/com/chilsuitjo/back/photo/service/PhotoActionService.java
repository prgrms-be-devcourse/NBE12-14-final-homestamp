package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionPhotos;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.member.service.TermsService;
import com.chilsuitjo.back.photo.dto.ErasePhotoRequest;
import com.chilsuitjo.back.photo.dto.ErasePhotoResponse;
import com.chilsuitjo.back.photo.dto.PhotoVisibilityResponse;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityRepository;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityStateStore;
import com.chilsuitjo.back.photo.rule.PhotoVisibilityTransitions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 사진을 올린 회원의 링크 공개·잘못 올림 표시·개인정보 지우기 명령. 트랜잭션은 파이프라인이 연다. */
@Service
@RequiredArgsConstructor
public class PhotoActionService {

  private final PhotoRepository photos;
  private final PhotoVisibilityRepository visibilities;
  private final ActionPipeline pipeline;
  private final PhotoVisibilityStateStore store;
  private final PhotoVisibilityTransitions transitions;
  private final TermsService terms;
  private final PhotoService photoService;

  public record ChangeResult(PhotoVisibilityResponse photo, boolean replayed) {}

  public record EraseResult(ErasePhotoResponse photo, boolean replayed) {}

  public ChangeResult change(UUID photoId, UUID memberId, String key, ActionType type) {
    if (!ActionPhotos.changesPresentation(type)) {
      throw new IllegalArgumentException("사진의 공개나 표시를 바꾸는 행동이 아니에요");
    }
    UUID roomId =
        photos
            .findRoomRecordIdById(photoId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    var command =
        new ActionCommand(
            roomId,
            Actor.member(memberId),
            type,
            key,
            ActionTarget.photo(photoId),
            null,
            null,
            null,
            Map.of());
    var result = pipeline.execute(command, store, transitions);
    var presentation = result.state().presentation();
    return new ChangeResult(
        new PhotoVisibilityResponse(
            photoId, presentation.hiddenOnLink(), presentation.markedWrongAt()),
        result.action().replayed());
  }

  /**
   * 개인정보 사진 지우기(06 PHO-5, 4-6). 올린 사람만, 되돌릴 수 없다. {@code redactedUpload}가 있으면 같은 트랜잭션에서 가린 사본을
   * 붙인다(PHO-5d). 정산 완료·합류 전 기록·공유 중단에도 된다(PHO-5c, {@code ActionType.ERASE_PHOTO}).
   *
   * <p>바뀐 약관을 확인하기 전에도 지우기는 받지만(CONS-4b 권리 행사), 가린 사본은 새 사진을 올리는 일이라 {@code upload-tickets}와 같이
   * {@code TERMS_UPDATE_REQUIRED}로 막는다. 본문을 봐야 해서 {@code TermsGateInterceptor}는 이 주소를 빼 두고 여기서
   * 판단한다(#338 리뷰 4).
   *
   * <p>응답은 파이프라인이 끝난 뒤 DB에서 읽는다. 같은 키로 다시 오면 저장을 다시 하지 않으므로, 처음 요청의 지운 시각·사본 ID를 그대로 돌려주기 위해서다.
   */
  public EraseResult erase(UUID photoId, UUID memberId, String key, ErasePhotoRequest request) {
    String redactedUpload = request == null ? null : request.redactedUpload();
    if (redactedUpload != null && redactedUpload.isBlank()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    if (redactedUpload != null) {
      terms.requireUpToDate(memberId);
    }
    UUID roomId =
        photos
            .findRoomRecordIdById(photoId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    var command =
        new ActionCommand(
            roomId,
            Actor.member(memberId),
            ActionType.ERASE_PHOTO,
            key,
            ActionTarget.photo(photoId),
            null,
            null,
            null,
            Map.of());
    var result =
        pipeline.execute(
            command,
            store.erasing(redactedUpload),
            transitions,
            () -> {
              if (redactedUpload != null) {
                photoService.prepare(roomId, memberId, List.of(redactedUpload));
              }
            });
    Instant erasedAt =
        visibilities.findById(photoId).map(PhotoVisibility::getErasedAt).orElseThrow();
    UUID copyId = photos.findIdByRedactedFromPhotoId(photoId).orElse(null);
    return new EraseResult(
        new ErasePhotoResponse(photoId, erasedAt, copyId), result.action().replayed());
  }
}
