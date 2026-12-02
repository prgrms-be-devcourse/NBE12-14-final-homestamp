package com.chilsuitjo.back.room.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.room.dto.ResumeSharingPreview;
import com.chilsuitjo.back.room.dto.ResumeSharingRequest;
import com.chilsuitjo.back.room.dto.SharingChanged;
import com.chilsuitjo.back.room.service.SharingService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 공유 그만두기·다시 공유하기 API(06 4-3, CONS-3). 상태를 바꾸는 둘은 {@code Idempotency-Key}가 필요하고, 같은 키로 다시 오면 {@code
 * Idempotent-Replayed: true}를 붙인다(06 4-0). 200과 {@code {roomRecordId, myStatus, sharingStoppedAt}}.
 */
@RestController
@RequiredArgsConstructor
public class SharingController {

  private final SharingService sharing;

  /** 공유 그만두기(S-09). */
  @PostMapping("/api/rooms/{id}/stop-sharing")
  public ResponseEntity<SharingChanged> stop(
      @PathVariable UUID id,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String idempotencyKey) {
    return respond(sharing.stop(id, memberId, idempotencyKey));
  }

  /** 다시 공유 미리보기(CONS-3h). */
  @GetMapping("/api/rooms/{id}/resume-sharing/preview")
  public ResumeSharingPreview preview(@PathVariable UUID id, @LoginMember UUID memberId) {
    return sharing.preview(id, memberId);
  }

  /** 다시 공유하기. 본문 {@code {consentVersion, seenRecordCount}}. */
  @PostMapping("/api/rooms/{id}/resume-sharing")
  public ResponseEntity<SharingChanged> resume(
      @PathVariable UUID id,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @RequestBody(required = false) ResumeSharingRequest request) {
    return respond(
        sharing.resume(
            id,
            memberId,
            idempotencyKey,
            request == null ? null : request.consentVersion(),
            request == null ? null : request.seenRecordCount()));
  }

  private static ResponseEntity<SharingChanged> respond(SharingChanged.Result result) {
    ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
    if (result.replayed()) {
      ok.header(RoomPartController.REPLAYED, "true");
    }
    return ok.body(result.body());
  }
}
