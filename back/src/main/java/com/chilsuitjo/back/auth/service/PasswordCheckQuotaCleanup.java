package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.repository.PasswordCheckQuotaRepository;
import com.chilsuitjo.back.auth.repository.VerificationResendRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 지난 비밀번호 확인 횟수 줄({@code pw-check:})과 인증 다시 받기 간격 기록 줄({@code verify-resend:}, #638) 정리(05 {@code
 * rate_counter} "이틀 지나면 지움", 06 0-1 {@code rate.counter.retention}). auth가 쓰는 두 키를 한 번에 지운다. 오늘과
 * 어제({@code app.zone} 날짜)는 남긴다: 한도는 오늘 줄만 보고 어제 줄은 자정 직후 늦게 끝난 셈을 위해, 간격 기록은 자정 직전 실패를 위해 어제 줄까지
 * 본다. 문자 한도 줄 정리({@code SmsQuotaCleanup})와 같은 방식이다.
 */
@Service
public class PasswordCheckQuotaCleanup {

  private static final Logger log = LoggerFactory.getLogger(PasswordCheckQuotaCleanup.class);

  private final PasswordCheckQuotaRepository quota;
  private final VerificationResendRepository resends;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final ZoneId zone;

  public PasswordCheckQuotaCleanup(
      PasswordCheckQuotaRepository quota,
      VerificationResendRepository resends,
      TransactionTemplate transaction,
      Clock clock,
      @Value("${app.zone}") ZoneId zone) {
    this.quota = quota;
    this.resends = resends;
    this.transaction = transaction;
    this.clock = clock;
    this.zone = zone;
  }

  /** 어제보다 앞 날짜의 확인 횟수 줄과 간격 기록 줄을 지운다. 지운 줄 수(둘을 합침). */
  public int purge() {
    LocalDate yesterday = LocalDate.ofInstant(clock.instant(), zone).minusDays(1);
    Integer deleted =
        transaction.execute(
            status -> quota.deleteBefore(yesterday) + resends.deleteBefore(yesterday));
    int count = deleted == null ? 0 : deleted;
    if (count > 0) {
      log.info("지난 비밀번호 확인 횟수·인증 간격 기록 줄을 지움: count={}", count);
    }
    return count;
  }
}
