package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestOpening;
import com.chilsuitjo.back.notification.rule.RoomPhase;
import java.time.Instant;
import java.util.Objects;

/**
 * 호실 단계와 두 자리. {@code mine}은 행동하는 측, {@code counterpart}는 반대 측(decisions 2026-11-19). 단계는 열 수 있는 확인
 * 요청을 정한다(03 K "거주 종료 뒤", #86).
 *
 * <p>공유 중단 제한은 "상대 탈퇴가 앞선다"(03 B, 06 CONS-3p·3q)라서 자리 하나만 보고 정할 수 없다. 그래서 판단을 여기에 둔다. {@code
 * RoomGate.mySharingStopped}와 같은 기준이다.
 */
public record RoomParties(RoomPhase phase, PartyFacts mine, PartyFacts counterpart) {

  public RoomParties {
    Objects.requireNonNull(phase, "phase");
    Objects.requireNonNull(mine, "mine");
    Objects.requireNonNull(counterpart, "counterpart");
  }

  /** 내 공유 중단 제한이 살아 있나. 내가 그만뒀어도 상대가 탈퇴하면 풀린다(06 CONS-3p). */
  public boolean mySharingStoppedApplies() {
    return mine.sharingStoppedAt() != null && !counterpart.withdrawn();
  }

  /** 상대 공유 중단 제한이 살아 있나. 상대가 탈퇴했으면 남은 공유 중단 시각은 보지 않는다(06 CONS-3q). */
  public boolean counterpartSharingStoppedApplies() {
    return counterpart.sharingStoppedAt() != null && !counterpart.withdrawn();
  }

  /**
   * 탈퇴 기준 시각: 상대가 탈퇴했을 때 그 측 기록을 계속 빼는 시각. 탈퇴한 상대의 <b>지금</b> {@code sharing_stopped_at}이고, 상대가 탈퇴하지
   * 않았거나 그 측이 공유를 그만두지 않았으면 null이다(decisions 2026-11-30 (라), 03 6-4, 06 KEEP-4g). 그 시각 뒤 탈퇴자가 남긴
   * 기록은 상대가 본 적이 없어 빠지고, 내가 그만둔 동안 탈퇴자가 남긴 기록은 공동 기록으로 보인다. 내 공유 중단 시각은 보지 않는다.
   *
   * <p>수리 상세·목록·경과·내려받기·점검·부위·입주일이 이 규칙 하나를 쓴다(#314 선행 계약 3번, #579). 탈퇴는 {@code
   * sharing_stopped_at}을 지우지 않는다(decisions 2026-11-26).
   */
  public Instant departedCutoff() {
    return departedCutoff(counterpart.withdrawn(), counterpart.sharingStoppedAt());
  }

  /**
   * {@link #departedCutoff()}의 규칙. room이 엔티티로 읽은 자리({@code RoomSeats.departedCutoffFor})에서도 같은 값을
   * 내도록 연다.
   *
   * @param counterpartWithdrawn 상대 자리가 탈퇴함인가
   * @param counterpartSharingStoppedAt 상대 자리에 남아 있는 공유 중단 시각. 없으면 null
   */
  public static Instant departedCutoff(
      boolean counterpartWithdrawn, Instant counterpartSharingStoppedAt) {
    return counterpartWithdrawn ? counterpartSharingStoppedAt : null;
  }

  /** 지금 호실 단계에서 이 종류의 확인 요청을 열 수 있나({@link RequestOpening}). */
  public boolean canOpen(RequestKind kind) {
    return RequestOpening.allowed(phase, kind);
  }
}
