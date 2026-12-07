package com.chilsuitjo.back;

import static com.chilsuitjo.back.global.security.ProdLoginTestSupport.prodLoginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.global.config.ssm.SsmTestParameterSource;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.repository.DisabledSmsGateway;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.service.DisabledVerificationSmsSender;
import com.chilsuitjo.back.notification.service.FakeVerificationSmsSender;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.RecipientDirectory;
import com.chilsuitjo.back.notification.service.VerificationSmsSender;
import com.chilsuitjo.back.photo.service.JpaPhotoService;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.room.service.JpaRecipientDirectory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springdoc.webmvc.api.OpenApiWebMvcResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 문자를 끈 운영(prod + {@code app.sms.mode=disabled}, 첫 v0.2 배포 판. yml prod는 이제 solapi라 여기서 지정)은 정상
 * 기동하고, 문자를 보내지 않으며 성공으로 남기지 않는다(decisions 2026-11-25 운영 문자 모드). prod는 운영처럼 가짜 SSM에서 키·화면 주소·사진 버킷을
 * 받는다(다른 출처로 덮으면 SsmProdSettingsGuard가 시작을 막는다). DB만 Testcontainers 연결 정보로 바뀐다(운영 jar에는 없음). 사진 버킷은
 * 이름만 쓰고 S3는 부르지 않는다. prod 앱은 Flyway를 돌리지 않으므로 DB는 배포 순서처럼 스키마를 먼저 적용해 둔다({@link ProdTestSchema},
 * #173).
 */
@Import(ProdTestSchema.MigratedDatabase.class)
// 사진 파일 삭제 작업자를 켜야 prod가 시작한다(S3DeleteWorkerGuard). 하루 뒤에야 처음 돌아 S3를 부르지 않는다
@SpringBootTest(
    properties = {
      // yml prod는 solapi(팀 내부 판)다. 문자를 끈 판(disabled)의 계약을 그대로 보려고 모드와 결과 조회를 그 판 값으로 둔다
      "app.sms.mode=disabled",
      "app.delivery.poller.enabled=false",
      "app.outbox.worker.enabled=false",
      // yml prod는 재통지 작업자를 켠다(v0.4). 문자를 끈 판은 재통지 작업자도 꺼야 시작한다(RenotifySchedulerTest가 거절을 봄)
      "app.wait.renotify-worker.enabled=false",
      "app.photo-erase.worker.enabled=true",
      "app.photo-erase.worker.interval-ms=86400000"
    })
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@ExtendWith(OutputCaptureExtension.class)
class ProdDisabledContextTest {

  @BeforeAll
  static void provideFakeSsmSettings() {
    SsmTestParameterSource.setParameters(SsmTestParameterSource.validParameters());
  }

  @AfterAll
  static void resetFakeSsmSettings() {
    SsmTestParameterSource.reset();
  }

  private static final String PHONE = "01098765432";

  @Autowired private ApplicationContext context;
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private NoticeOutbox noticeOutbox;
  @Autowired private OutboxWorker worker;
  @Autowired private TransactionTemplate transaction;
  @Autowired private RecipientDirectory recipients;

  @BeforeEach
  void clean() {
    jdbc.update("DELETE FROM state.phone_verification");
    jdbc.update("DELETE FROM state.rate_counter");
  }

  /** prod yml의 사진 창구는 실제 구현이다(값이 없으면 가짜가 떠 붙인 사진이 메모리에만 남음, PhotoServiceGuard). */
  @Test
  void prod는_실제_사진_창구로_뜬다() {
    assertThat(context.getBean(PhotoService.class)).isInstanceOf(JpaPhotoService.class);
  }

  @Test
  void 문자_부품은_모두_disabled이고_가짜는_없다() {
    assertThat(context.getBean(SmsGateway.class)).isInstanceOf(DisabledSmsGateway.class);
    assertThat(context.getBean(VerificationSmsSender.class))
        .isInstanceOf(DisabledVerificationSmsSender.class);
    // 번호 조회는 보내기와 다른 일이라 꺼진 문자 방식에서도 실제 구현이다(decisions 2026-11-29 NOTI-8, #83 (ㄱ))
    assertThat(context.getBean(RecipientDirectory.class)).isInstanceOf(JpaRecipientDirectory.class);
    assertThat(context.getBeanNamesForType(FakeSmsGateway.class)).isEmpty();
    assertThat(context.getBeanNamesForType(FakeVerificationSmsSender.class)).isEmpty();
  }

  @Test
  void API_문서를_만들지_않는다() {
    assertThat(context.getBeanNamesForType(OpenApiWebMvcResource.class)).isEmpty();
  }

  @Test
  void 인증_문자는_보내지_않고_SMS_SEND_FAILED로_답하며_인증_행을_남기지_않는다(CapturedOutput output) throws Exception {
    mvc.perform(
            post("/api/auth/phone-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"" + PHONE + "\",\"purpose\":\"SIGNUP\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SMS_SEND_FAILED"));

    assertThat(jdbc.queryForObject("SELECT count(*) FROM state.phone_verification", Long.class))
        .isZero();
    assertThat(output).contains("인증 문자를 보내지 않음").doesNotContain(PHONE);
  }

  @Test
  void 번호_조회는_지어낸_번호를_돌려주지_않는다() {
    // 실제 구현이라 DB의 인증 번호만 돌려준다. 인증 번호가 없는 회원이면 빈 값이다
    UUID noPhone = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        noPhone);
    assertThat(recipients.phoneOfMember(noPhone)).isEmpty();
  }

  @Test
  void 통지는_성공으로_남지_않고_문자_작업은_다시_보내지_않게_끝난다() {
    UUID room = UUID.randomUUID();
    UUID party = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999997', '테스트', '꺼짐동')"
            + " ON CONFLICT DO NOTHING");
    jdbc.update(
        """
        INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999997', '꺼짐 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, status, created_at, version)
        VALUES (?, ?, 'LANDLORD', 'INVITED', CURRENT_TIMESTAMP, 0)
        """,
        party,
        room);
    UUID noticeId =
        transaction.execute(status ->
            noticeOutbox.enqueueSms(
                new SmsNoticeCommand(room, party, NoticeKind.REQUEST, null, null)));

    worker.runOnce();
    worker.runOnce();

    Map<String, Object> notice =
        jdbc.queryForMap("SELECT * FROM state.notice WHERE id = ?", noticeId);
    assertThat(notice.get("status")).isEqualTo("REQUESTED");
    assertThat(notice.get("sent_at")).isNull();
    assertThat(notice.get("provider_message_id")).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.outbox WHERE dedupe_key = ?",
                String.class,
                "sms:" + noticeId))
        .isEqualTo("FAILED");
  }

  @Test
  void 문자가_꺼져도_초대와_번호_고치기는_되고_번호는_읽지만_문자는_보내지_않는다() throws Exception {
    // NOTI-8 (ㄱ), #83: 읽기와 보내기는 다른 일이다. 지금 발급은 아직 번호를 읽지 않아(HMAC은 NOTI-8 다음 PR) 이 테스트는 resolve를 직접
    // 불러 disabled에서도 실제 조회가 되는지 본다. 발급이 resolve를 부르게 되면 같은 테스트가 "disabled 초대가 500이 되지 않음"을 지킨다
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999996', '테스트', '꺼짐초대동')"
            + " ON CONFLICT DO NOTHING");
    UUID me = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member (id, display_name, phone, phone_verified_at, status, created_at, version)
        VALUES (?, '김하늘', '01055550001', CURRENT_TIMESTAMP, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        me);
    // prod는 약관 다시 확인 게이트가 켜져 있어 지금 판(처리 안내 2026-12-07, 나머지 v1)으로 확인한 회원이어야 초대할 수 있다
    for (String[] ack :
        new String[][] {
          {"AGE_14_CONFIRMED", "v1"}, {"TERMS_AGREED", "v1"}, {"PRIVACY_NOTICE_ACK", "2026-12-07"}
        }) {
      jdbc.update(
          "INSERT INTO record.member_acknowledgement (id, member_id, kind, text_version, agreed_at, created_at)"
              + " VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
          UUID.randomUUID(),
          me,
          ack[0],
          ack[1]);
    }
    UUID room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999996', '꺼짐 초대 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, 'TENANT', ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        me);
    UUID counterpart = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, status, created_at, version)
        VALUES (?, ?, 'LANDLORD', 'EMPTY', CURRENT_TIMESTAMP, 0)
        """,
        counterpart,
        room);

    mvc.perform(
            post("/api/rooms/{id}/invite", room)
                .with(prodLoginAs(me))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"phone\":\"01055550002\",\"consentVersion\":\""
                        + CURRENT
                        + "\",\"record\":null}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("INVITED"));
    // 실제 번호 조회가 disabled에서도 켜져 초대 번호를 읽는다
    assertThat(recipients.resolve(counterpart)).isEqualTo(new Recipient.Invitee("01055550002"));

    mvc.perform(
            post("/api/rooms/{id}/counterpart-phone", room)
                .with(prodLoginAs(me))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"01055550003\",\"consentVersion\":\"" + CURRENT + "\"}"))
        .andExpect(status().isOk());
    assertThat(recipients.resolve(counterpart)).isEqualTo(new Recipient.Invitee("01055550003"));

    // 문자는 보내지 않는다: 작업자는 disabled에서 받는 사람을 읽지 않고 줄을 끝내며, 통지는 보냄으로 가지 않는다
    worker.runOnce();
    worker.runOnce();
    worker.runOnce();
    List<Map<String, Object>> notices =
        jdbc.queryForList(
            "SELECT id, status, sent_at FROM state.notice WHERE room_record_id = ?", room);
    assertThat(notices).isNotEmpty();
    for (Map<String, Object> notice : notices) {
      assertThat(notice.get("sent_at")).isNull();
      assertThat(notice.get("status")).isIn("REQUESTED", "CANCELLED");
      assertThat(
              jdbc.queryForList(
                  "SELECT status FROM state.outbox WHERE dedupe_key = ?",
                  String.class,
                  "sms:" + notice.get("id")))
          .allMatch(status -> !status.equals("DONE") && !status.equals("SENDING"));
    }
  }
}
