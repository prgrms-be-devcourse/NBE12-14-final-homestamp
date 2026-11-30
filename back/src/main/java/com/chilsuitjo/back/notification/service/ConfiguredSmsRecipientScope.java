package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.rule.SmsMode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** {@link SmsRecipientScope}의 설정 구현. 값 검사는 {@link SmsModeGuard}가 시작할 때 이미 했다. */
@Service
class ConfiguredSmsRecipientScope implements SmsRecipientScope {

  private static final Logger log = LoggerFactory.getLogger(ConfiguredSmsRecipientScope.class);

  private final boolean teamOnly;
  private final Set<String> allowlist;
  private final PhoneHmacs hmacs;
  private final Counter blocked;

  ConfiguredSmsRecipientScope(
      @Value("${app.sms.mode:}") String mode,
      @Value("${app.sms.solapi.recipients:}") String recipients,
      @Value("${app.sms.solapi.allowlist:}") String allowlist,
      PhoneHmacs hmacs,
      MeterRegistry meters) {
    boolean solapi = SmsMode.parse(mode).filter(m -> m == SmsMode.SOLAPI).isPresent();
    // solapi에서 범위 값은 SmsModeGuard가 team-only·all만 통과시킨다. 그래도 all이 아니면 좁은 쪽(team-only)으로 본다
    this.teamOnly = solapi && !SmsModeGuard.RECIPIENTS_ALL.equals(recipients);
    // fake·disabled는 목록을 읽지 않는다(남아 있는 틀린 값으로 시작이 막히지 않게)
    this.allowlist = solapi ? SmsModeGuard.allowlist(allowlist) : Set.of();
    this.hmacs = hmacs;
    this.blocked = Counter.builder("homestamp.sms.recipient.blocked").register(meters);
  }

  @Override
  public boolean allows(String phone) {
    if (!teamOnly) {
      return true;
    }
    boolean allowed = allowlist.contains(hmacs.phoneHmac(phone));
    if (!allowed) {
      blocked.increment();
      log.info("운영 문자 범위(team-only) 밖이라 업체를 부르지 않음");
    }
    return allowed;
  }
}
