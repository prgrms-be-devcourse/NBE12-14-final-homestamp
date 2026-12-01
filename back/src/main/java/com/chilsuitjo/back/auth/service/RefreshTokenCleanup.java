package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.repository.RefreshTokenRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 만료된 리프레시 토큰 행을 지운다(05 {@code refresh_token}, 03 6-5, 04 "켜질 때 따라잡기"의 "끝난 리프레시 토큰", #587).
 *
 * <p>지우는 행: {@code expires_at ≤ 지금}, 그리고 탈퇴한 회원의 행(만료 전이어도, #775: 그 전 판의 탈퇴나 배포 전환 중 이전 판 앱이 처리한
 * 탈퇴는 폐기만 해서 남음). 폐기만 되고 만료 전인 행은 남긴다: 그 토큰이 다시 오면 재사용 감지(묶음 폐기, 불변식 12)가 그 행을 읽는다. 만료된 토큰은 폐기 여부와
 * 상관없이 {@code LOGIN_REQUIRED}라, 지운 뒤 다시 와도 답(모르는 토큰 = {@code LOGIN_REQUIRED})이 같다.
 *
 * <p>{@code replaced_by_id}는 같은 표를 가리키는 FK다. 재발급마다 새 행의 만료를 다시 세서 앞 행이 먼저 만료되므로 보통은 가리키는 행이 같은 묶음에
 * 함께 들어온다. 가리키는 행이 묶음 밖에 남으면(다른 요청이 잠가 건너뜀 등) 가리켜지는 행은 이번에 지우지 않고 다음 번에 지운다.
 *
 * <ul>
 *   <li>한 번 돌 때 기준 시각은 하나다
 *   <li>묶음마다 따로 커밋한다. 한 묶음이 실패하면 그 묶음만 되돌아가고 남은 줄은 다음 번에 지운다
 *   <li>한 번에 최대 {@code batchSize × maxBatches}줄. 더 남으면 다음 번에 이어서 지운다
 *   <li>여러 번·여러 앱이 돌아도 같다(이미 지운 줄은 없고, 잠긴 줄은 건너뜀)
 * </ul>
 *
 * <p>예약 실행(켜질 때 + 일정 간격)은 {@code global/scheduler}가 연결한다. 로그에는 지운 줄 수만 남긴다(토큰·해시를 남기지 않음).
 */
@Service
public class RefreshTokenCleanup {

  private static final Logger log = LoggerFactory.getLogger(RefreshTokenCleanup.class);

  private final RefreshTokenRepository tokens;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final int batchSize;
  private final int maxBatches;

  public RefreshTokenCleanup(
      RefreshTokenRepository tokens,
      TransactionTemplate transaction,
      Clock clock,
      @Value("${app.auth.cleanup.batch-size:500}") int batchSize,
      @Value("${app.auth.cleanup.max-batches:20}") int maxBatches) {
    if (batchSize < 1 || maxBatches < 1) {
      throw new IllegalArgumentException("app.auth.cleanup.batch-size·max-batches는 1 이상이어야 해요");
    }
    this.tokens = tokens;
    this.transaction = transaction;
    this.clock = clock;
    this.batchSize = batchSize;
    this.maxBatches = maxBatches;
  }

  /**
   * 지금 만료된 리프레시 토큰 행을 지운다.
   *
   * @return 이번에 지운 줄 수
   */
  public int purgeExpired() {
    Instant now = clock.instant();
    int total = 0;
    for (int batch = 0; batch < maxBatches; batch++) {
      Batch result = transaction.execute(status -> deleteBatch(now));
      if (result == null) {
        break;
      }
      total += result.deleted();
      // 덜 찼으면 남은 줄이 없고, 하나도 못 지웠으면 같은 줄을 다시 고르므로 다음 번으로 넘긴다
      if (result.picked() < batchSize || result.deleted() == 0) {
        break;
      }
    }
    if (total > 0) {
      log.info("만료된 리프레시 토큰을 지움: count={}", total);
    }
    return total;
  }

  private Batch deleteBatch(Instant now) {
    List<UUID> picked = tokens.lockExpired(now, batchSize);
    if (picked.isEmpty()) {
      return new Batch(0, 0);
    }
    Set<UUID> deletable = new HashSet<>(picked);
    List<Object[]> referrers = tokens.findReferrers(picked);
    // 묶음 밖에 남는 행이 가리키는 행은 뺀다. 뺀 행이 또 가리키는 행도 빼야 하므로 바뀌지 않을 때까지 되풀이한다
    boolean changed = true;
    while (changed) {
      changed = false;
      for (Object[] row : referrers) {
        UUID referrer = (UUID) row[0];
        UUID target = (UUID) row[1];
        if (!deletable.contains(referrer) && deletable.remove(target)) {
          changed = true;
        }
      }
    }
    int deleted = deletable.isEmpty() ? 0 : tokens.deleteByIds(deletable);
    return new Batch(picked.size(), deleted);
  }

  private record Batch(int picked, int deleted) {}
}
