package com.chilsuitjo.back.notification.dto;

import java.util.List;
import java.util.UUID;

/**
 * 확인 카드 목록(또는 모은 문자의 남은 한 건 상세)을 화면이 실제로 그린 뒤 보내는 본문(06 4-1 {@code POST
 * /api/rooms/{id}/requests/shown}, #471·#678).
 *
 * @param requestIds 화면이 실제로 그린 요청. 서버는 이 밖으로 넓히지 않는다
 * @param openedNoticeId 모은 문자 링크로 왔을 때만: 연 통지(그 문자를 이끈 통지). 연결·다시 공유 목록에서는 보내지 않는다
 */
public record RequestsShown(List<UUID> requestIds, UUID openedNoticeId) {

  /**
   * @param viewed 이번에 열람으로 바꾼 통지 수(서비스 안 알림·문자)
   */
  public record Result(int viewed) {}
}
