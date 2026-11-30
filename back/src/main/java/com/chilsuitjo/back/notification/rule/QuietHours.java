package com.chilsuitjo.back.notification.rule;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Objects;
import java.util.Optional;

/**
 * 문자를 보내지 않는 밤 시간(06 0-1 {@code notice.quiet-hours} 21:00–08:00, 03 K, 정보통신망법 제50조). 시각은 {@code
 * app.zone} 달력으로 본다. 인증 문자는 이 규칙을 쓰지 않는다(decisions 2026-11-18, 아웃박스를 거치지 않음).
 *
 * @param start 보류를 시작하는 시각(이 시각 포함)
 * @param end 보류가 끝나 보내기 시작하는 시각(이 시각부터 보냄)
 */
public record QuietHours(LocalTime start, LocalTime end, ZoneId zone) {

  public QuietHours {
    Objects.requireNonNull(start, "start");
    Objects.requireNonNull(end, "end");
    Objects.requireNonNull(zone, "zone");
    if (start.equals(end)) {
      // 같으면 "보류 없음"인지 "하루 종일"인지 알 수 없다
      throw new IllegalArgumentException("notice.quiet-hours의 시작과 끝이 같아요");
    }
  }

  /** 지금이 보류 시간이면 보내도 되는 가장 이른 시각, 아니면 빈 값. */
  public Optional<Instant> holdUntil(Instant now) {
    ZonedDateTime local = now.atZone(zone);
    LocalTime time = local.toLocalTime();
    boolean overnight = start.isAfter(end);
    if (overnight) {
      if (!time.isBefore(start)) {
        return Optional.of(at(local.plusDays(1)));
      }
      return time.isBefore(end) ? Optional.of(at(local)) : Optional.empty();
    }
    return !time.isBefore(start) && time.isBefore(end) ? Optional.of(at(local)) : Optional.empty();
  }

  /**
   * 하루 한도에 닿은 문자를 보낼 시각: 다음 날 보류가 끝나는 시각(06 0-1 "하루 문자 한도를 넘으면" 다음 날 08시). 한도는 {@code app.zone}의
   * 날짜로 센다.
   */
  public Instant nextDayStart(Instant now) {
    return at(now.atZone(zone).plusDays(1));
  }

  private Instant at(ZonedDateTime day) {
    return day.toLocalDate().atTime(end).atZone(zone).toInstant();
  }
}
