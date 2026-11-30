package com.chilsuitjo.back.photo.controller;

import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.photo.dto.PhotoVisibilityResponse;
import com.chilsuitjo.back.photo.service.PhotoActionService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 등록한 사진의 링크 공개와 잘못 올림 표시를 바꾼다(06 4-5, PHO-3·9). */
@RestController
@RequestMapping("/api/photos/{photoId}")
@RequiredArgsConstructor
public class PhotoActionController {

  private final PhotoActionService actions;

  @PostMapping("/hide-on-link")
  public ResponseEntity<PhotoVisibilityResponse> hideOnLink(
      @PathVariable UUID photoId,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String key) {
    return change(photoId, memberId, key, ActionType.HIDE_PHOTO);
  }

  @PostMapping("/show-on-link")
  public ResponseEntity<PhotoVisibilityResponse> showOnLink(
      @PathVariable UUID photoId,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String key) {
    return change(photoId, memberId, key, ActionType.SHOW_PHOTO);
  }

  @PostMapping("/mark-wrong")
  public ResponseEntity<PhotoVisibilityResponse> markWrong(
      @PathVariable UUID photoId,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String key) {
    return change(photoId, memberId, key, ActionType.MARK_PHOTO_WRONG);
  }

  @PostMapping("/unmark-wrong")
  public ResponseEntity<PhotoVisibilityResponse> unmarkWrong(
      @PathVariable UUID photoId,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String key) {
    return change(photoId, memberId, key, ActionType.UNMARK_PHOTO_WRONG);
  }

  private ResponseEntity<PhotoVisibilityResponse> change(
      UUID photoId, UUID memberId, String key, ActionType type) {
    var result = actions.change(photoId, memberId, key, type);
    var response = ResponseEntity.ok();
    if (result.replayed()) {
      response.header("Idempotent-Replayed", "true");
    }
    return response.body(result.photo());
  }
}
