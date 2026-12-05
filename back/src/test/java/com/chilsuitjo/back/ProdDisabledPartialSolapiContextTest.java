package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.config.ssm.SsmConfigParameter;
import com.chilsuitjo.back.global.config.ssm.SsmTestParameterSource;
import com.chilsuitjo.back.notification.repository.DisabledSmsGateway;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.repository.SolapiClient;
import com.chilsuitjo.back.notification.repository.SolapiSettings;
import com.chilsuitjo.back.notification.repository.SolapiSmsGateway;
import com.chilsuitjo.back.notification.service.DisabledVerificationSmsSender;
import com.chilsuitjo.back.notification.service.SolapiVerificationSmsSender;
import com.chilsuitjo.back.notification.service.VerificationSmsSender;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 문자를 끈 운영(prod + {@code app.sms.mode=disabled}, 첫 v0.2 배포 판. yml prod는 이제 solapi라 여기서 지정)에서 SSM에
 * 솔라피 키가 일부만 미리 들어 있어도 정상 기동하고, 솔라피 부품은 하나도 만들지 않는다(업체를 부를 길이 없음). 키를 먼저 넣고 나중에 모드를 바꾸는 순서를 막지 않는다.
 */
@Import(ProdTestSchema.MigratedDatabase.class)
// 사진 파일 삭제 작업자를 켜야 prod가 시작한다(S3DeleteWorkerGuard). 하루 뒤에야 처음 돌아 S3를 부르지 않는다
@SpringBootTest(
    properties = {
      // yml prod는 solapi(팀 내부 판)다. 문자를 끈 판(disabled)의 계약을 그대로 보려고 모드와 결과 조회를 그 판 값으로 둔다
      "app.sms.mode=disabled",
      "app.delivery.poller.enabled=false",
      "app.outbox.worker.enabled=false",
      // yml prod는 재통지 작업자를 켠다(v0.3). 문자를 끈 판은 재통지 작업자도 꺼야 시작한다(RenotifySchedulerTest가 거절을 봄)
      "app.wait.renotify-worker.enabled=false",
      "app.photo-erase.worker.enabled=true",
      "app.photo-erase.worker.interval-ms=86400000"
    })
@ActiveProfiles("prod")
class ProdDisabledPartialSolapiContextTest {

  @BeforeAll
  static void provideFakeSsmSettings() {
    List<SsmConfigParameter> parameters = new ArrayList<>(SsmTestParameterSource.validParameters());
    parameters.add(
        new SsmConfigParameter(
            "/homestamp/prod/app/" + "app.sms.solapi.api-key", "test-key", "SecureString"));
    SsmTestParameterSource.setParameters(parameters);
  }

  @AfterAll
  static void resetFakeSsmSettings() {
    SsmTestParameterSource.reset();
  }

  @Autowired private ApplicationContext context;

  @Test
  void 꺼진_문자_방식은_그대로이고_솔라피_부품은_만들지_않는다() {
    assertThat(context.getBean(SmsGateway.class)).isInstanceOf(DisabledSmsGateway.class);
    assertThat(context.getBean(VerificationSmsSender.class))
        .isInstanceOf(DisabledVerificationSmsSender.class);
    assertThat(context.getBeanNamesForType(SolapiClient.class)).isEmpty();
    assertThat(context.getBeanNamesForType(SolapiSettings.class)).isEmpty();
    assertThat(context.getBeanNamesForType(SolapiSmsGateway.class)).isEmpty();
    assertThat(context.getBeanNamesForType(SolapiVerificationSmsSender.class)).isEmpty();
  }
}
