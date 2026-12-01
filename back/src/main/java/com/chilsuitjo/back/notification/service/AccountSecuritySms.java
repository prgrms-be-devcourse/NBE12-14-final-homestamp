package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.SmsQuotaRepository;
import com.chilsuitjo.back.notification.rule.VerificationSendResult;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 계정 보안 문자 "비밀번호가 바뀌었어요"(06 ACC-4a·5b, 03 L, #261 A·D 합의 7268042594·7268364829·7272346989). auth가
 * 비밀번호 변경·재설정을 <b>커밋한 뒤</b> 부른다. 같은 내용의 서비스 안 알림({@code PASSWORD_CHANGED})은 변경과 같은 트랜잭션에 이미
 * 남았다(#606).
 *
 * <p>인증 문자와 같은 길이다: 아웃박스·통지·모으기·밤 보류를 쓰지 않고 바로 한 번 보낸다. 수신 거부 목록·문자 설정과 상관없이 보내고(본인이 하지 않은 변경을 알아채는
 * 보호라 끄면 사라짐), 21~08시에도 보낸다. 자동으로 다시 보내지 않는다.
 *
 * <p>순서는 인증 문자와 같다: 전체 신규 문자 보류(#639) → 운영 문자 범위(#588) → 서비스 전체 한도({@code sms-total}, 인증 몫까지 {@code
 * sms.daily.total}) → 보내기. 보류 중이거나 범위 밖이거나 한도에 닿았으면 업체를 부르지 않고 한도도 쓰지 않는다. 번호별·계정별 한도는 세지 않는다(비밀번호를
 * 자주 바꾸는 것은 #269 확인 한도가 막는다).
 *
 * <ul>
 *   <li>{@code SENT}: 보냈다
 *   <li>{@code NOT_SENT}(설정 오류·범위 밖·연결 실패 등 나가지 않음이 확실함): 센 {@code sms-total}을 센 날짜에서 되돌린다
 *   <li>{@code FAILED}·{@code UNKNOWN}: 되돌리지도 다시 보내지도 않는다(업체가 받았거나 받았을 수 있음)
 * </ul>
 *
 * <p>번호가 없으면(인증이 풀린 계정, 03 L) 아무것도 하지 않는다. 예외를 던지지 않는다: 비밀번호 변경은 이미 성공했다. 로그에는 결과 종류만 남기고 번호·본문을
 * 남기지 않는다.
 */
@Service
public class AccountSecuritySms {

  private static final Logger log = LoggerFactory.getLogger(AccountSecuritySms.class);
  static final String TOTAL = "sms-total";

  private final SmsSendHold sendHold;
  private final SmsRecipientScope scope;
  private final SmsQuotaRepository quota;
  private final VerificationSmsSender sender;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final ZoneId zone;
  private final int totalLimit;

  public AccountSecuritySms(
      SmsSendHold sendHold,
      SmsRecipientScope scope,
      SmsQuotaRepository quota,
      VerificationSmsSender sender,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.zone}") ZoneId zone,
      @Value("${sms.daily.total}") int totalLimit) {
    this.sendHold = sendHold;
    this.scope = scope;
    this.quota = quota;
    this.sender = sender;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.zone = zone;
    this.totalLimit = totalLimit;
  }

  /**
   * 비밀번호가 바뀌었다고 그 계정의 인증된 번호로 알린다. 트랜잭션 밖(커밋 뒤)에서 부른다. 트랜잭션 안에서 부르면 보내지 않는다(롤백될 변경을 알리지 않게).
   *
   * @param phone 그 계정의 인증된 번호(정규화된 값). 없으면 {@code null}
   */
  public void passwordChanged(String phone) {
    if (phone == null) {
      log.info("계정 보안 문자를 보내지 않음(인증된 번호 없음)");
      return;
    }
    // 트랜잭션 안에서 부르면 변경이 아직 커밋되지 않아 되돌려질 수 있다. 롤백된 변경을 알리지 않게 보내지 않는다(부르는 쪽 버그)
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      log.error("계정 보안 문자를 트랜잭션 안에서 불러 보내지 않음(커밋 뒤에 불러야 함)");
      return;
    }
    try {
      send(phone);
    } catch (RuntimeException e) {
      // 한도를 센 뒤 실패했으면 되돌리지 않는다(나갔는지 모르면 보낸 것으로 봄)
      log.error("계정 보안 문자를 보내지 못함: error={}", e.getClass().getName());
    }
  }

  private void send(String phone) {
    if (sendHold.isHeld()) {
      log.warn("전체 문자 보류 중이라 계정 보안 문자를 보내지 않음");
      return;
    }
    if (!scope.allows(phone)) {
      log.warn("계정 보안 문자를 보내지 않음(운영 문자 범위 밖)");
      return;
    }
    LocalDate day = LocalDate.ofInstant(clock.instant(), zone);
    Boolean counted = transaction.execute(status -> quota.tryCount(TOTAL, day, totalLimit));
    if (!Boolean.TRUE.equals(counted)) {
      log.warn("서비스 전체 문자 한도에 닿아 계정 보안 문자를 보내지 않음");
      return;
    }
    VerificationSendResult result = sender.sendAccountSecurity(phone);
    switch (result) {
      case SENT -> log.info("계정 보안 문자를 보냄");
      case NOT_SENT -> {
        transaction.executeWithoutResult(status -> quota.giveBack(TOTAL, day));
        log.warn("계정 보안 문자가 나가지 않음(한도 되돌림)");
      }
      case FAILED -> log.warn("계정 보안 문자 발송 실패(다시 보내지 않음)");
      case UNKNOWN -> log.warn("계정 보안 문자 발송 결과 모름(보낸 것으로 봄)");
    }
  }
}
