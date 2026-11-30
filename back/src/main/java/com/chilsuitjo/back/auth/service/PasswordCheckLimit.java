package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.repository.PasswordCheckQuotaRepository;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 현재 비밀번호 확인 횟수 제한(06 0-1 {@code password.check.daily.member}, #269). 비밀번호 변경({@code POST
 * /api/me/password})과 탈퇴({@code POST /api/me/withdraw})를 합쳐 회원마다 하루({@code app.zone} 날짜)에 센다.
 *
 * <p>맞았든 틀렸든 <b>확인 시도를 모두</b> 센다. 비밀번호를 확인(BCrypt)하기 <b>전에</b>, 본 트랜잭션과 따로 커밋되는 트랜잭션에서 센다: 본 트랜잭션이
 * {@code PASSWORD_MISMATCH}로 되돌아가도 센 것은 남고, 동시에 몰려온 요청도 한도를 넘지 않는다. 한도를 넘은 요청은 확인까지 가지 않는다.
 *
 * <p>로그인은 여기서 세지 않는다. 이메일만 알면 남의 계정을 잠글 수 있어서 nginx IP 제한(04 3-2)이 맡는다.
 */
@Service
public class PasswordCheckLimit {

  private final PasswordCheckQuotaRepository quota;
  private final TransactionTemplate separate;
  private final Clock clock;
  private final ZoneId zone;
  private final int dailyLimit;

  public PasswordCheckLimit(
      PasswordCheckQuotaRepository quota,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.zone}") ZoneId zone,
      @Value("${password.check.daily.member}") int dailyLimit) {
    if (dailyLimit < 1) {
      throw new IllegalStateException("password.check.daily.member는 1 이상이어야 한다: " + dailyLimit);
    }
    this.quota = quota;
    this.separate = new TransactionTemplate(transactionManager);
    this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.clock = clock;
    this.zone = zone;
    this.dailyLimit = dailyLimit;
  }

  /**
   * 확인 한 번을 센다. 비밀번호를 확인하기 전에 부른다.
   *
   * @throws BusinessException {@code RATE_LIMITED}(오늘 한도를 다 씀, 다음 날 00:00({@code app.zone})까지 남은
   *     시간을 {@code Retry-After}로)
   */
  public void consume(UUID memberId) {
    Instant now = clock.instant();
    LocalDate today = LocalDate.ofInstant(now, zone);
    if (!Boolean.TRUE.equals(
        separate.execute(status -> quota.tryAdd(memberId, today, dailyLimit)))) {
      Instant nextDay = today.plusDays(1).atStartOfDay(zone).toInstant();
      throw new BusinessException(ErrorCode.RATE_LIMITED, Duration.between(now, nextDay));
    }
  }
}
