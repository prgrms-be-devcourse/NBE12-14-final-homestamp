package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.room.rule.PartyStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * 공유 그만두기·다시 공유하기의 결과(06 4-3 {@code stop-sharing}·{@code resume-sharing}, CONS-3). 결과 알림({@code
 * SHARING_STOPPED}, 건수 없이 기간만, 03 6-2·#314 7308035785)은 알림함이 보여 주고 여기에는 담지 않는다. 다시 공유한 뒤 "확인할 것
 * N건"은 화면이 내가 답할 것을 읽어 그린 뒤 {@code POST /api/rooms/{id}/requests/shown}으로 적는다(06 CONS-3j·3k, 연결 뒤
 * 목록과 같음).
 *
 * @param roomRecordId 호실 기록
 * @param myStatus 내 자리의 지금 상태. 그만뒀으면 {@code SHARING_STOPPED}, 다시 공유했으면 {@code CONNECTED}. 같은 키로 다시
 *     온 요청이면 그사이 바뀐 상태일 수 있다
 * @param sharingStoppedAt 내가 지금 그만둔 시각. 공유 중이면 null
 */
public record SharingChanged(UUID roomRecordId, PartyStatus myStatus, Instant sharingStoppedAt) {

  /**
   * 서비스 결과.
   *
   * @param body 응답 본문
   * @param replayed 같은 키로 다시 온 요청이라 새로 남긴 행동이 없는지(06 4-0)
   */
  public record Result(SharingChanged body, boolean replayed) {}
}
