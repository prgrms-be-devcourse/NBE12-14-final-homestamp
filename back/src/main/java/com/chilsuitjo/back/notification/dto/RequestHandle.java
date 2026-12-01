package com.chilsuitjo.back.notification.dto;

import java.util.UUID;

/**
 * 연 요청. 같은 대상·종류에 열린 요청이 이미 있으면 새로 만들지 않고 그 요청을 돌려준다({@code created = false}, 기록당 확인 요청은 하나, 03 "문자
 * 도배 막기"). 받을 사람이 다시 오지 않으면(상대 탈퇴) 요청 없이 {@link #notOpened()}다.
 */
public record RequestHandle(UUID requestId, boolean created) {

  private static final RequestHandle NOT_OPENED = new RequestHandle(null, false);

  public RequestHandle {
    if (created && requestId == null) {
      throw new IllegalArgumentException("새로 연 요청에는 ID가 있어야 해요");
    }
  }

  /**
   * 받을 사람이 없어 요청을 만들지 않았다({@code WaitService.open}, 상대 탈퇴, #314). 행동(사실 기록)은 그대로 남고 요청만 없다. {@code
   * requestId}는 null이다.
   */
  public static RequestHandle notOpened() {
    return NOT_OPENED;
  }

  /** 요청이 있나(새로 열었거나 열린 요청에 묶임). */
  public boolean opened() {
    return requestId != null;
  }
}
