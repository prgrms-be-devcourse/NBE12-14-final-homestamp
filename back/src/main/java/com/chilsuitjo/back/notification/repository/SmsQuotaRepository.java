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

  /** {@link #tryCount}로 센 하나를 되돌린다(0 밑으로는 내리지 않음). 요청이 업체로 나가지 않은 것이 확실할 때만 부른다. */
  public void giveBack(String counterKey, LocalDate day) {
    entityManager
        .createNativeQuery(
            """
            UPDATE state.rate_counter SET count = count - 1
            WHERE counter_key = :counterKey AND window_date = :day AND count > 0
            """)
        .setParameter("counterKey", counterKey)
        .setParameter("day", day)
        .executeUpdate();
  }

  /**
   * 문자 한도 줄 중 {@code before}보다 앞 날짜를 지운다(05 {@code rate_counter} "이틀 지나면 지움"). 문자 키({@code
   * sms:}·{@code sms-member:}·{@code sms-total}·계정 한도 알림 한 번 {@code sms-member-notice:})만 지운다: 같은
   * 표의 다른 키(사진 업로드 표, 초대 다시 보내기 8일 등)는 그 주인이 정리한다. 지운 줄 수.
   */
  public int deleteSmsBefore(LocalDate before) {
    return entityManager
        .createNativeQuery(
            """
            DELETE FROM state.rate_counter
            WHERE window_date < :before
              AND (counter_key = 'sms-total' OR counter_key LIKE 'sms:%' OR counter_key LIKE 'sms-member:%'
                   OR counter_key LIKE 'sms-member-notice:%')
            """)
        .setParameter("before", before)
        .executeUpdate();
  }
}
