package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class ConfiguredSmsRecipientScopeTest {

  private static final String ALLOWED = "a".repeat(64);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final PhoneHmacs hmacs = phone -> phone.equals("01011112222") ? ALLOWED : "b".repeat(64);

  private ConfiguredSmsRecipientScope scope(String mode, String recipients) {
    return new ConfiguredSmsRecipientScope(mode, recipients, ALLOWED, hmacs, meters);
  }

  @Test
  void team_only는_허용_목록의_번호만_보내고_막은_수를_센다() {
    SmsRecipientScope scope = scope("solapi", "team-only");

    assertThat(scope.allows("01011112222")).isTrue();
    assertThat(scope.allows("01099998888")).isFalse();
    assertThat(meters.get("homestamp.sms.recipient.blocked").counter().count()).isEqualTo(1);
  }

  @Test
  void all이면_모두_보낸다() {
    assertThat(scope("solapi", "all").allows("01099998888")).isTrue();
  }

  @Test
  void fake_disabled는_업체를_부르지_않으니_막지_않는다() {
    assertThat(scope("fake", "").allows("01099998888")).isTrue();
    assertThat(scope("disabled", "").allows("01099998888")).isTrue();
  }

  @Test
  void solapi에서_범위가_all이_아니면_좁은_쪽으로_본다() {
    assertThat(scope("solapi", "").allows("01099998888")).isFalse();
    assertThat(scope("solapi", "ALL").allows("01099998888")).isFalse();
  }
}
