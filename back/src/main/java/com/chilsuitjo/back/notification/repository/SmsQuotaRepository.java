package com.chilsuitjo.back.notification.repository;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 하루 문자 한도를 센다(05 {@code rate_counter}: {@code sms:<번호 HMAC>}, {@code sms-total}). 한도 미만일 때만 +1을 한
 * 문장으로 해서, 작업자 둘이나 인증 요청이 동시에 세도 한도를 넘지 않는다. 트랜잭션 안에서만 부른다.
 */
@Repository
@RequiredArgsConstructor
public class SmsQuotaRepository {

  private final EntityManager entityManager;

  /** 한도 미만이면 하나 더하고 true. 한도에 닿았으면 그대로 두고 false. {@code limit}이 1보다 작으면 세지 않고 false. */
  public boolean tryCount(String counterKey, LocalDate day, int limit) {
    if (limit < 1) {
      return false;
    }
    return entityManager
            .createNativeQuery(
                """
                INSERT INTO state.rate_counter AS c (counter_key, window_date, count)
                VALUES (:counterKey, :day, 1)
                ON CONFLICT (counter_key, window_date)
                DO UPDATE SET count = c.count + 1 WHERE c.count < :limit
                """)
            .setParameter("counterKey", counterKey)
            .setParameter("day", day)
            .setParameter("limit", limit)
            .executeUpdate()
        > 0;
  }
}
