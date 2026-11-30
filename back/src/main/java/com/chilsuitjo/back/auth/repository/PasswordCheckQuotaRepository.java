package com.chilsuitjo.back.auth.repository;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 회원별 하루 현재 비밀번호 확인 횟수를 센다(05 {@code rate_counter}, 키 {@code pw-check:<회원 ID>}, #269). 비밀번호 변경과 탈퇴가
 * 같은 줄을 쓴다.
 */
@Repository
@RequiredArgsConstructor
public class PasswordCheckQuotaRepository {

  static final String KEY_PREFIX = "pw-check:";

  private final EntityManager entityManager;

  /** 한도 미만일 때만 한 번 더한다. 한 문장이라 동시에 와도 한도를 넘지 않는다. 셌으면 {@code true}, 이미 한도면 {@code false}. */
  public boolean tryAdd(UUID memberId, LocalDate day, int dailyLimit) {
    return entityManager
            .createNativeQuery(
                """
                INSERT INTO state.rate_counter AS c (counter_key, window_date, count)
                SELECT :counterKey, :day, 1
                WHERE :dailyLimit >= 1
                ON CONFLICT (counter_key, window_date)
                DO UPDATE SET count = c.count + 1
                WHERE c.count < :dailyLimit
                """)
            .setParameter("counterKey", KEY_PREFIX + memberId)
            .setParameter("day", day)
            .setParameter("dailyLimit", dailyLimit)
            .executeUpdate()
        == 1;
  }

  /**
   * 확인 횟수 줄 중 {@code before}보다 앞 날짜를 지운다(05 {@code rate_counter} "이틀 지나면 지움"). 같은 표의 다른 키는 그 주인이
   * 정리한다. 지운 줄 수.
   */
  public int deleteBefore(LocalDate before) {
    return entityManager
        .createNativeQuery(
            """
            DELETE FROM state.rate_counter
            WHERE window_date < :before AND counter_key LIKE 'pw-check:%'
            """)
        .setParameter("before", before)
        .executeUpdate();
  }
}
