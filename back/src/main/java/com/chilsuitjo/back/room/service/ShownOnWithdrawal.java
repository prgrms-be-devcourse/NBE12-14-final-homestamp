package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.UUID;

/**
 * 탈퇴 때 남은 사람에게 이제 보이게 되는 기록의 공개 시각을 채우는 창구(decisions 2026-11-30 {@code first_shown_at} 줄, 05 2-10
 * "초안", #580). 머리({@code first_shown_at})를 가진 도메인이 각자 구현하고, {@code room}이 탈퇴 저장({@link
 * RoomWithdrawalService#leave}) 안에서 모든 구현을 부른다. 그 도메인들이 이미 {@code room}을 부르므로 고리가 생기지 않게 {@code
 * room}이 인터페이스를 둔다(09 3장 "{@code room} → {@code inspection}(인터페이스)"와 같은 방식).
 *
 * <p>구현: {@code inspection}(A), {@code repair_case}(B), {@code payment}(C).
 */
public interface ShownOnWithdrawal {

  /**
   * 이 호실에서 탈퇴하는 측이 만들어 아직 보인 적 없는({@code first_shown_at IS NULL}) 머리 가운데 <b>탈퇴 뒤 남은 사람에게 보이게 되는
   * 것</b>의 {@code first_shown_at}을 탈퇴 시각으로 채운다. 그 기록은 상대가 공유를 그만둔 동안 만든 것이라 남은 사람의 보기 고정이 탈퇴로 풀리는
   * 순간 실제로 보이게 된다. 채우지 않으면 탈퇴 삭제 ①({@code first_shown_at IS NULL} → 초안)이 공동 기록을 지운다.
   *
   * <p><b>고르는 기준(세 구현이 같음)</b>: 그 도메인의 보이는 범위 판단(03 3-1)을 탈퇴 기준 시각 = {@code withdrawerStoppedAt}으로
   * 본 값이다. 그래서 채우는 것과 ①로 지우는 것이 서로 겹치지 않고 빈틈도 없다.
   *
   * <ul>
   *   <li>{@code withdrawerStoppedAt} 뒤에 만든 머리는 채우지 않는다(그만둔 사람만 보는 기록, decisions 2026-11-30 (라)로
   *       지움)
   *   <li>그 시각에 초안이던 머리는 채우지 않는다(작성 중 점검·보내지 않은 초안, ①대로 지움). 시각이 없으면 지금 초안인지로 본다
   *   <li>상대가 그만둔 시각으로 아래를 자르지 않는다. 다른 채우는 길(만들 때·연결·다시 공유)에 빈틈이 있어 이미 보인 기록이 비어 있어도 지우지 않는다(05
   *       2-10 "애매하면 남긴다", #599 C 리뷰)
   *   <li>새 확인 요청은 어느 쪽에도 열지 않는다(탈퇴한 사람은 돌아오지 않고, 상대가 탈퇴한 뒤 남은 사람은 새 공동 확인을 만들 수 없다, 03 1-1·6-4)
   *   <li>행동 기록을 남기지 않는다(탈퇴는 행동이 아니다, {@link RoomWithdrawalService})
   * </ul>
   *
   * <p>{@code room}은 상대 자리가 지금 공유를 그만둔 채({@code SHARING_STOPPED})일 때만, 그 호실을 잠그고 탈퇴자 자리를 바꾸기 전에
   * 부른다. 회원 탈퇴 트랜잭션 안에서 불리며, 던지면 탈퇴 전체가 되돌아간다.
   *
   * @param roomRecordId 잠근 호실
   * @param withdrawerSide 탈퇴하는 측
   * @param withdrawerStoppedAt 탈퇴하는 측 자신의 지금 공유 중단 시각(탈퇴 기준 시각). 탈퇴 뒤 남은 사람 기준 {@code
   *     RoomParties.departedCutoff()}가 줄 값이다. 이 창구는 탈퇴자 자리를 바꾸기 전에 불려 그 시점의 {@code
   *     departedCutoff()}는 아직 null이다. 그만두지 않았거나 다시 공유했으면 null
   * @param at 탈퇴 시각(회원 {@code withdrawn_at}과 같은 값)
   */
  void markShownOnWithdrawal(
      UUID roomRecordId, PartySide withdrawerSide, Instant withdrawerStoppedAt, Instant at);
}
