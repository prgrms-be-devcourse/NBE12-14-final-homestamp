package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.SmsQuotaRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 지난 문자 한도 줄 정리(05 {@code rate_counter} "이틀 지나면 지움"). 오늘과 어제({@code app.zone} 날짜)는 남긴다: 한도는 오늘 줄만
 * 보고, 어제 줄은 자정 직후 늦게 끝난 셈과 운영 확인을 위해 남긴다. 한도 줄은 보낸 횟수일 뿐 발송 시도·전달 결과·복구가 보는 기록(아웃박스·통지)이 아니다. 서비스 안
 * 알림 정리와 같은 일정({@code app.notification.cleanup.*})으로 돈다.
 */
@Service
public class SmsQuotaCleanup {

  private static final Logger log = LoggerFactory.getLogger(SmsQuotaCleanup.class);

  private final SmsQuotaRepository quota;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final ZoneId zone;

  public SmsQuotaCleanup(
      SmsQuotaRepository quota,
      TransactionTemplate transaction,
      Clock clock,
      @Value("${app.zone}") ZoneId zone) {
    this.quota = quota;
    this.transaction = transaction;
    this.clock = clock;
    this.zone = zone;
  }

  /** 어제보다 앞 날짜의 문자 한도 줄을 지운다. 지운 줄 수. */
  public int purge() {
    LocalDate yesterday = LocalDate.ofInstant(clock.instant(), zone).minusDays(1);
    Integer deleted = transaction.execute(status -> quota.deleteSmsBefore(yesterday));
    int count = deleted == null ? 0 : deleted;
    if (count > 0) {
      log.info("지난 문자 한도 줄을 지움: count={}", count);
    }
    return count;
  }
}
