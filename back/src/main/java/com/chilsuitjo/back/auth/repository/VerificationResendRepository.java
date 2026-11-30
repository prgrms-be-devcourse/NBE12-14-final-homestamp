package com.chilsuitjo.back.auth.repository;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 지운 인증 시도의 다시 받기 간격 기록(05 {@code rate_counter}, 키 {@code verify-resend:<번호 HMAC>:<목적>}, #638).
 * 실패·미발송으로 인증 행을 지우면 간격을 셀 행이 없어져서, 그 시도의 발급 시각을 여기 남긴다. 표에 시각 칸이 없어 {@code count}에 그 날짜 ({@code
 * window_date}, {@code app.zone}) 0시부터 지난 초를 담는다. 하루 횟수가 아니라 시각이라 다른 키처럼 +1로 세지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class VerificationResendRepository {

  static final String KEY_PREFIX = "verify-resend:";

  private final EntityManager entityManager;

  /** 같은 진행(번호·목적)의 키. 원문 번호는 넣지 않는다. */
  public static String key(String phoneHmac, String purpose) {
    return KEY_PREFIX + phoneHmac + ":" + purpose;
  }

  /** 그 날짜 줄의 시각(0시부터 지난 초)을 남긴다. 이미 있으면 늦은 쪽을 남겨, 실패 처리가 늦게 와도 간격이 앞당겨지지 않는다. */
  public void record(String key, LocalDate day, int secondOfDay) {
    entityManager
        .createNativeQuery(
            """
            INSERT INTO state.rate_counter AS c (counter_key, window_date, count)
            VALUES (:counterKey, :day, :second)
            ON CONFLICT (counter_key, window_date)
            DO UPDATE SET count = GREATEST(c.count, EXCLUDED.count)
            """)
        .setParameter("counterKey", key)
        .setParameter("day", day)
        .setParameter("second", secondOfDay)
        .executeUpdate();
  }

  /** 그 날짜 줄의 시각(0시부터 지난 초). 없으면 비어 있다. */
  public Optional<Integer> secondOfDay(String key, LocalDate day) {
    List<?> rows =
        entityManager
            .createNativeQuery(
                """
                SELECT count FROM state.rate_counter
                WHERE counter_key = :counterKey AND window_date = :day
                """)
            .setParameter("counterKey", key)
            .setParameter("day", day)
            .getResultList();
    return rows.stream().findFirst().map(value -> ((Number) value).intValue());
  }

  /**
   * 간격 기록 줄 중 {@code before}보다 앞 날짜를 지운다(05 {@code rate_counter} "이틀 지나면 지움"). 같은 표의 다른 키는 그 주인이
   * 정리한다. 지운 줄 수.
   */
  public int deleteBefore(LocalDate before) {
    return entityManager
        .createNativeQuery(
            """
            DELETE FROM state.rate_counter
            WHERE window_date < :before AND counter_key LIKE 'verify-resend:%'
            """)
        .setParameter("before", before)
        .executeUpdate();
  }
}
