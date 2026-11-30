package com.chilsuitjo.back.photo.rule;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;

/**
 * 회원에게 사진 한 장이 보이나(03 3-1 "사진"·"작성 중 점검", 불변식 18). 내가 올린 사진은 늘 보이고, 상대가 올린 사진은 상대에게 보이기 시작한
 * 시각({@code photo_visibility.released_at})이 있고 기준 시각({@code RoomAccess.counterpartCutoff})보다 뒤가 아닐
 * 때만 보인다. {@code PhotoCountRepository.countVisible}의 SQL 조건과 같다.
 *
 * <p>기준 시각은 두 측 중 이른 공유 중단 시각이고, 상대가 탈퇴했으면 탈퇴자 자신의 지금 공유 중단 시각이다(decisions 2026-11-30 (라), 03 6-4).
 * 그래서 내가 그만둔 동안 탈퇴자가 올린 사진은 공동 기록으로 보이고, 탈퇴자가 자기가 그만둔 뒤 올린 사진은 계속 가려진다.
 *
 * <p>상대의 작성 중 점검 사진은 {@code released_at}이 비어 있어서 가려진다(#295). 그 점검에 확인 요청을 보내면 그 시각으로 채워지므로, 기준 시각 뒤
 * 보낸 확인 요청의 사진은 계속 가려진다({@code InspectionSight}와 같은 판단).
 */
public final class PhotoSight {

  private PhotoSight() {}

  /**
   * @param uploadedBy 사진을 올린 측
   * @param releasedAt 상대에게 보이기 시작한 시각. 보통 사진은 붙인 행동의 서버 시각, 작성 중 점검 사진은 확인 요청 시각. 아직 보이지 않으면 null
   * @param viewer 보는 회원의 측
   * @param counterpartCutoff 보는 회원 기준 상대 사진을 빼는 시각({@code RoomAccess.counterpartCutoff}). 없으면 null
   */
  public static boolean visibleTo(
      PartySide uploadedBy, Instant releasedAt, PartySide viewer, Instant counterpartCutoff) {
    if (uploadedBy == viewer) {
      return true;
    }
    return releasedAt != null
        && (counterpartCutoff == null || !releasedAt.isAfter(counterpartCutoff));
  }
}
