package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.SmsQuotaRepository;
import com.chilsuitjo.back.notification.rule.QuietHours;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 아웃박스 문자를 업체에 넘기기 직전에 보는 두 문(06 0-1, NOTI-1b·9). 둘 다 문자를 버리지 않고 <b>미룬다</b>. 미룬 것은 실패도 무응답도 아니다:
 * 통지는 {@code REQUESTED}로 남고 기다림은 전달된 시각부터 세므로(03 1-4) 받는 사람이 불리해지지 않는다.
 *
 * <ol>
 *   <li>밤 보류({@code notice.quiet-hours}): 보내지 않고 끝나는 시각으로 미룬다
 *   <li>하루 한도: 받는 번호({@code sms.daily.recipient})와 서비스 전체({@code sms.daily.total})를 한 트랜잭션에서 함께 센다.
 *       하나라도 닿으면 둘 다 되돌리고 다음 날 보류가 끝나는 시각으로 미룬다
 * </ol>
 *
 * <p>세는 단위는 업체를 부르는 한 번이다(모으기 전이라 아웃박스 한 줄 = 문자 한 통, NOTI-9d). 센 뒤 업체가 실패로 답하거나 결과를 몰라도 되돌리지 않는다(인증
 * 문자와 같은 원칙, decisions 2026-11-18). 그래서 업체에 닿지 못해 다시 시도하면 다시 센다.
 *
 * <p>아직 없는 것: 보낸 사람 계정 한도({@code sms.daily.member})와 그 서비스 안 알림, 전체 한도의 Slack 알림(지금은 숫자만 로그). 받는 번호
 * 한도에 닿은 사실은 보낸 쪽에 이유를 말하지 않는다(decisions 2026-11-13).
 *
 * <p>{@code app.sms.send-gate.enabled}는 테스트 클래스패스에서만 끈다: 테스트는 실제 시계와 같은 번호·같은 DB를 함께 써서, 켜 두면 밤에
 * 돌리거나 한 번호로 다섯 통을 넘기는 다른 테스트가 미뤄진다. 이 문을 보는 테스트는 켜고 시각을 정해 부른다. {@code prod}에서 끄면 시작하지 않는다.
 */
@Service
public class SmsSendGate {

  private static final Logger log = LoggerFactory.getLogger(SmsSendGate.class);

  private final SmsQuotaRepository quota;
  private final PhoneHmacs phoneHmacs;
  private final TransactionTemplate transaction;
  private final QuietHours quietHours;
  private final ZoneId zone;
  private final int recipientLimit;
  private final int totalLimit;
  private final boolean enabled;

  public SmsSendGate(
      SmsQuotaRepository quota,
      PhoneHmacs phoneHmacs,
      PlatformTransactionManager transactionManager,
      @Value("${app.zone}") ZoneId zone,
      @Value("${notice.quiet-hours.start}") LocalTime quietStart,
      @Value("${notice.quiet-hours.end}") LocalTime quietEnd,
      @Value("${sms.daily.recipient}") int recipientLimit,
      @Value("${sms.daily.total}") int totalLimit,
      @Value("${app.sms.send-gate.enabled:true}") boolean enabled,
      Environment environment) {
    if (!enabled && environment.acceptsProfiles(Profiles.of("prod"))) {
      throw new IllegalStateException("prod에서는 밤 보류·하루 문자 한도(app.sms.send-gate.enabled)를 끌 수 없어요");
    }
    this.quota = quota;
    this.phoneHmacs = phoneHmacs;
    this.transaction = new TransactionTemplate(transactionManager);
    this.zone = zone;
    this.quietHours = new QuietHours(quietStart, quietEnd, zone);
    this.recipientLimit = recipientLimit;
    this.totalLimit = totalLimit;
    this.enabled = enabled;
  }

  /** 밤 보류 시간이면 보낼 시각. 아무것도 세지 않는다. */
  Optional<Instant> quietUntil(Instant now) {
    if (!enabled) {
      return Optional.empty();
    }
    return quietHours.holdUntil(now);
  }

  /**
   * 이 문자 한 통을 오늘 한도에 센다. 셌으면 빈 값이고 바로 보내면 된다. 한도에 닿았으면 아무것도 세지 않고 보낼 시각을 돌려준다. 번호는 HMAC으로만 키에 쓴다.
   * DB·HMAC 오류는 예외로 올린다(보내지 않고 다시 시도).
   */
  Optional<Instant> takeQuota(String phone, Instant now) {
    if (!enabled) {
      return Optional.empty();
    }
    LocalDate day = LocalDate.ofInstant(now, zone);
    String recipientKey = "sms:" + phoneHmacs.phoneHmac(phone);
    Limit hit =
        transaction.execute(status -> {
          if (!quota.tryCount(recipientKey, day, recipientLimit)) {
            status.setRollbackOnly();
            return Limit.RECIPIENT;
          }
          if (!quota.tryCount("sms-total", day, totalLimit)) {
            status.setRollbackOnly();
            return Limit.TOTAL;
          }
          return null;
        });
    if (hit == null) {
      return Optional.empty();
    }
    if (hit == Limit.TOTAL) {
      // 06 NOTI-9c: 숫자만 알린다(번호·회원·호실 없이). Slack 연결 전에는 로그로 둔다
      log.warn("서비스 전체 하루 문자 한도에 닿아 미룸: limit={}", totalLimit);
    }
    return Optional.of(quietHours.nextDayStart(now));
  }

  private enum Limit {
    RECIPIENT,
    TOTAL
  }
}
