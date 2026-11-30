package com.chilsuitjo.back.notification.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.notification.dto.NoticeResendResult;
import com.chilsuitjo.back.notification.service.NoticeResendService;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 통지(06 4-9). */
@RestController
@RequiredArgsConstructor
public class NoticeController {

  static final String REPLAYED = "Idempotent-Replayed";

  private final NoticeResendService resends;

  /** 최종 실패 뒤 다시 보내기(한 번, NOTI-6b). 응답은 새 통지 ID. */
  @PostMapping("/api/notices/{id}/resend")
  public ResponseEntity<Map<String, UUID>> resend(
      @PathVariable UUID id,
      @LoginMember UUID memberId,
      @RequestHeader("Idempotency-Key") String idempotencyKey) {
    NoticeResendResult result = resends.resend(id, memberId, idempotencyKey);
    ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
    if (result.replayed()) {
      ok.header(REPLAYED, "true");
    }
    return ok.body(Map.of("noticeId", result.noticeId()));
  }
}
