package com.chilsuitjo.back.notification.dto;

import java.util.Objects;
import java.util.UUID;

/**
 * 다시 보내기 결과(06 4-9 {@code POST /api/notices/{id}/resend}).
 *
 * @param noticeId 다시 보낸 새 통지. 보낸 측의 통지 상태 한 줄은 이제 이 통지다
 * @param replayed 같은 키로 다시 온 요청이라 처음 결과를 돌려줬나
 */
public record NoticeResendResult(UUID noticeId, boolean replayed) {

  public NoticeResendResult {
    Objects.requireNonNull(noticeId, "noticeId");
  }
}
