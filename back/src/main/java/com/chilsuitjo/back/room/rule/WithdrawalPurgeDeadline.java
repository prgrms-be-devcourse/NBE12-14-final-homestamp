package com.chilsuitjo.back.room.rule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

/**
 * 탈퇴 파기 기한(06 {@code withdrawal.purge-within} 5d, 달력 기준, decisions 2026-11-15, #775 D 운영 계약 5). 탈퇴
 * 시각을 Asia/Seoul 날짜로 바꿔 5일을 더한 날의 끝(그다음 날 0시 전)까지다. 예: 3월 1일 23:59 KST 탈퇴 → 3월 6일 끝까지, 3월 7일
 * 0시(KST)부터 기한 초과.
 */
public final class WithdrawalPurgeDeadline {

  public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
  public static final int DAYS = 5;

  private WithdrawalPurgeDeadline() {}

  /** 지워야 하는 마지막 날(이날 끝까지). */
  public static LocalDate lastDay(Instant withdrawnAt) {
    return LocalDate.ofInstant(Objects.requireNonNull(withdrawnAt, "withdrawnAt"), ZONE)
        .plusDays(DAYS);
  }

  /** 지금이 마지막 날을 넘겼는지. */
  public static boolean overdue(Instant withdrawnAt, Instant now) {
    return LocalDate.ofInstant(now, ZONE).isAfter(lastDay(withdrawnAt));
  }

  /** 기한 임박(D-1): 넘기지 않았고 오늘이 마지막 날 전날이거나 마지막 날이다. */
  public static boolean dueSoon(Instant withdrawnAt, Instant now) {
    LocalDate today = LocalDate.ofInstant(now, ZONE);
    LocalDate last = lastDay(withdrawnAt);
    return !today.isAfter(last) && !today.isBefore(last.minusDays(1));
  }
}
