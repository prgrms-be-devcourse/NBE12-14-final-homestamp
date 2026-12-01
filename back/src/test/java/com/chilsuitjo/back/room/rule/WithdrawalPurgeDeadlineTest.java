package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** 탈퇴 파기 기한 경계(#775 D 운영 계약 5: Asia/Seoul 날짜 + 5일 그날 끝까지, 달력 기준). */
class WithdrawalPurgeDeadlineTest {

  /** 3월 1일 23:59:59 KST. */
  private static final Instant LATE_ON_FIRST = Instant.parse("2026-03-01T14:59:59Z");

  /** 3월 2일 00:00 KST(UTC로는 아직 3월 1일). */
  private static final Instant START_OF_SECOND = Instant.parse("2026-03-01T15:00:00Z");

  @Test
  void lastDayFollowsSeoulDateNotUtcDate() {
    assertThat(WithdrawalPurgeDeadline.lastDay(LATE_ON_FIRST)).isEqualTo(LocalDate.of(2026, 3, 6));
    assertThat(WithdrawalPurgeDeadline.lastDay(START_OF_SECOND))
        .isEqualTo(LocalDate.of(2026, 3, 7));
  }

  @Test
  void overdueStartsAtMidnightKstAfterTheLastDay() {
    Instant lastMoment = Instant.parse("2026-03-06T14:59:59Z"); // 3월 6일 23:59:59 KST
    Instant nextMidnight = Instant.parse("2026-03-06T15:00:00Z"); // 3월 7일 00:00 KST

    assertThat(WithdrawalPurgeDeadline.overdue(LATE_ON_FIRST, lastMoment)).isFalse();
    assertThat(WithdrawalPurgeDeadline.overdue(LATE_ON_FIRST, nextMidnight)).isTrue();
  }

  @Test
  void dueSoonIsTheDayBeforeAndTheLastDay() {
    Instant dayBeforeBefore = Instant.parse("2026-03-04T14:59:59Z"); // 3월 4일 끝 KST
    Instant dayBefore = Instant.parse("2026-03-04T15:00:00Z"); // 3월 5일 0시 KST
    Instant lastMoment = Instant.parse("2026-03-06T14:59:59Z");
    Instant overdue = Instant.parse("2026-03-06T15:00:00Z");

    assertThat(WithdrawalPurgeDeadline.dueSoon(LATE_ON_FIRST, dayBeforeBefore)).isFalse();
    assertThat(WithdrawalPurgeDeadline.dueSoon(LATE_ON_FIRST, dayBefore)).isTrue();
    assertThat(WithdrawalPurgeDeadline.dueSoon(LATE_ON_FIRST, lastMoment)).isTrue();
    assertThat(WithdrawalPurgeDeadline.dueSoon(LATE_ON_FIRST, overdue)).isFalse();
  }
}
