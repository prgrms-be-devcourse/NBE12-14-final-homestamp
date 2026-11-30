package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.repository.PhoneVerificationRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 더는 쓰이지 않는 휴대폰 인증 행을 지운다(05 {@code phone_verification} "하루 뒤 정리", 03 6-5, 06 0-1 {@code
 * verify.code.retention}, #587).
 *
 * <p>지우는 행: 만료 시각({@code expires_at}, 인증한 행은 인증 표 만료 시각)에서 {@code verify.code.retention}이 지났고, 오늘
 * ({@code app.zone}) 이전에 만든 행. 하루 횟수(오늘 만든 행)·다시 받기 간격(마지막 행의 만든 시각)·인증 표 쓰기(만료 전 행)가 읽는 행은 남는다.
 *
 * <ul>
 *   <li>한 번 돌 때 기준 시각은 하나다
 *   <li>묶음마다 따로 커밋한다. 한 묶음이 실패하면 그 묶음만 되돌아가고 남은 줄은 다음 번에 지운다
 *   <li>한 번에 최대 {@code batchSize × maxBatches}줄. 더 남으면 다음 번에 이어서 지운다
 *   <li>여러 번·여러 앱이 돌아도 같다(이미 지운 줄은 없고, 잠긴 줄은 건너뜀)
 * </ul>
 *
 * <p>예약 실행(켜질 때 + 일정 간격)은 {@code global/scheduler}가 연결한다. 로그에는 지운 줄 수만 남긴다(번호·코드를 남기지 않음).
 */
@Service
public class PhoneVerificationCleanup {

  private static final Logger log = LoggerFactory.getLogger(PhoneVerificationCleanup.class);

  private final PhoneVerificationRepository verifications;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final ZoneId zone;
  private final Duration retention;
  private final int batchSize;
  private final int maxBatches;

  public PhoneVerificationCleanup(
      PhoneVerificationRepository verifications,
      TransactionTemplate transaction,
      Clock clock,
      @Value("${app.zone}") ZoneId zone,
      @Value("${verify.code.retention}") Duration retention,
      @Value("${app.auth.cleanup.batch-size:500}") int batchSize,
      @Value("${app.auth.cleanup.max-batches:20}") int maxBatches) {
    if (retention.isNegative()) {
      throw new IllegalArgumentException("verify.code.retention은 0 이상이어야 해요");
    }
    if (batchSize < 1 || maxBatches < 1) {
      throw new IllegalArgumentException("app.auth.cleanup.batch-size·max-batches는 1 이상이어야 해요");
    }
    this.verifications = verifications;
    this.transaction = transaction;
    this.clock = clock;
    this.zone = zone;
    this.retention = retention;
    this.batchSize = batchSize;
    this.maxBatches = maxBatches;
  }

  /**
   * 지울 때가 된 인증 행을 지운다.
   *
   * @return 이번에 지운 줄 수
   */
  public int purge() {
    Instant now = clock.instant();
    Instant expiredBefore = now.minus(retention);
    Instant startOfToday = LocalDate.ofInstant(now, zone).atStartOfDay(zone).toInstant();
    int total = 0;
    for (int batch = 0; batch < maxBatches; batch++) {
      Integer deleted =
          transaction.execute(
              status -> verifications.deleteStale(expiredBefore, startOfToday, batchSize));
      int count = deleted == null ? 0 : deleted;
      total += count;
      if (count < batchSize) {
        break;
      }
    }
    if (total > 0) {
      log.info("지난 휴대폰 인증 행을 지움: count={}", total);
    }
    return total;
  }
}
