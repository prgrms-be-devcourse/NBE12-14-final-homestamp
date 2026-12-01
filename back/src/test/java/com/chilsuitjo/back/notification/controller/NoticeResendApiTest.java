package com.chilsuitjo.back.notification.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * NOTI-6b 다시 보내기({@code POST /api/notices/{id}/resend}, 06 4-9, 03 1-1·K)를 실제 API·pipeline·DB로 본다.
 * 요청·통지는 바로 넣는다(최종 실패는 작업자·전달 결과 조회가 만드는 상태라 여기서는 결과만 둔다). 설정은 {@code FirstRequestNoticeTest}와 같아
 * 컨텍스트를 같이 쓴다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NoticeResendApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private com.chilsuitjo.back.notification.service.NoticeWaitStart waitStart;
  @Autowired private com.chilsuitjo.back.notification.repository.NoticeRepository notices;

  @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID tenantParty;
  private UUID landlordParty;
  private String landlordPhone;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = insertRoom();
    tenant = member(null);
    landlordPhone = phone();
    landlord = member(landlordPhone);
    tenantParty = seat("TENANT", tenant, "CONNECTED");
    landlordParty = seat("LANDLORD", landlord, "CONNECTED");
  }

  @Test
  void 보낸_측이_최종_실패한_문자를_다시_보내면_같은_요청의_새_통지와_문자_줄과_행동이_남는다() throws Exception {
    UUID request = request("END_REQUEST", "TENANT");
    UUID failed = notice(request, landlordParty, null, "REQUEST", "SMS", "FAILED");

    String body =
        resend(failed, tenant, "k1")
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist("Idempotent-Replayed"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID resent = UUID.fromString(body.replaceAll(".*\"noticeId\":\"([^\"]+)\".*", "$1"));

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT response_request_id, recipient_party_id, link_id, kind, channel, status,"
                + " resend_of_notice_id FROM state.notice WHERE id = ?",
            resent);
    assertThat(row)
        .containsEntry("response_request_id", request)
        .containsEntry("recipient_party_id", landlordParty)
        .containsEntry("link_id", null)
        .containsEntry("kind", "REQUEST")
        .containsEntry("channel", "SMS")
        .containsEntry("status", "REQUESTED")
        .containsEntry("resend_of_notice_id", failed);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.outbox WHERE dedupe_key = ? AND status = 'PENDING'",
                Integer.class,
                "sms:" + resent))
        .isEqualTo(1);
    // 원래 통지는 그대로 최종 실패다(상태는 앞으로만, 03 K)
    assertThat(statusOf(failed)).isEqualTo("FAILED");
    Map<String, Object> action =
        jdbc.queryForMap(
            "SELECT actor_side, actor_member_id, payload->>'resentNoticeId' AS resent"
                + " FROM record.action WHERE type = 'RESEND_NOTICE' AND notice_id = ?",
            failed);
    assertThat(action)
        .containsEntry("actor_side", "TENANT")
        .containsEntry("actor_member_id", tenant)
        .containsEntry("resent", resent.toString());
  }

  @Test
  void 보낸_쪽_목록의_resend는_실행과_같은_판단이고_다시_보내면_비거나_받는_쪽에는_없다() throws Exception {
    UUID request = request("END_REQUEST", "TENANT");
    UUID failed = notice(request, landlordParty, null, "REQUEST", "SMS", "FAILED");

    sentRequests(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].requestId").value(request.toString()))
        .andExpect(jsonPath("$[0].resend").value(failed.toString()));

    // 받는 회원이 문자를 끄면 실행도 막히고 목록에도 버튼이 없다
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(nullValue()));
    resend(failed, tenant, "off").andExpect(status().isConflict());
    jdbc.update("UPDATE state.member SET sms_enabled = true WHERE id = ?", landlord);

    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(failed.toString()));
    resend(failed, tenant, "k").andExpect(status().isOk());
    // 통지마다 한 번이라 다시 보낸 뒤에는 없다
    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(nullValue()));
    // 받는 쪽 목록에는 그 요청이 없다
    sentRequests(landlord).andExpect(jsonPath("$", hasSize(0)));
  }

  private ResultActions sentRequests(UUID memberId) throws Exception {
    return mvc.perform(
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/rooms/{id}/sent-requests", room)
            .with(loginAs(memberId)));
  }

  @Test
  void 같은_키로_다시_오면_처음_결과를_돌려주고_통지를_더_만들지_않는다() throws Exception {
    UUID failed =
        notice(request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");
    String first = resend(failed, tenant, "same").andReturn().getResponse().getContentAsString();

    resend(failed, tenant, "same")
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(
            result -> assertThat(result.getResponse().getContentAsString()).isEqualTo(first));

    assertThat(resendsOf(failed)).isEqualTo(1);
    assertThat(actions("RESEND_NOTICE")).isEqualTo(1);
  }

  @Test
  void 다시_보내기는_통지마다_한_번이고_다시_보낸_통지도_다시_보내지_않는다() throws Exception {
    UUID failed =
        notice(request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");
    String body = resend(failed, tenant, "a").andReturn().getResponse().getContentAsString();
    UUID resent = UUID.fromString(body.replaceAll(".*\"noticeId\":\"([^\"]+)\".*", "$1"));

    resend(failed, tenant, "b")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("RESEND_USED"));

    // 다시 보낸 통지도 최종 실패하면 또 보내지 않는다(그때는 "문자가 가지 않음", NOTI-6a)
    jdbc.update(
        "UPDATE state.notice SET status = 'FAILED', failed_at = now() WHERE id = ?", resent);
    resend(resent, tenant, "c")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("RESEND_USED"));
    assertThat(actions("RESEND_NOTICE")).isEqualTo(1);
  }

  // #588 다시 보내기는 묶음(처음 통지와 그 다시 보내기들) 전체에서 두 번까지. 두 번째는 첫 다시 보내기가 확인된 운영 원인으로 실패했을 때만

  @Test
  void 첫_다시_보내기가_운영_원인으로_실패하면_한_번_더_보내고_그_뒤에는_원인과_상관없이_더_보내지_않는다() throws Exception {
    UUID request = request("END_REQUEST", "TENANT");
    UUID failed = notice(request, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID first = resentId(resend(failed, tenant, "a").andExpect(status().isOk()));
    failWith(first, "OPERATIONAL");

    // 목록과 실행이 같은 판단이다
    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(first.toString()));
    UUID second = resentId(resend(first, tenant, "b").andExpect(status().isOk()));
    assertThat(resendsOf(first)).isEqualTo(1);
    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(nullValue()));

    // 두 번째도 운영 원인으로 실패해도 더 열지 않는다(묶음 전체 두 번)
    failWith(second, "OPERATIONAL");
    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(nullValue()));
    resend(second, tenant, "c")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("RESEND_USED"));
    // 처음 통지와 첫 다시 보내기도 이미 다시 보냈다
    resend(failed, tenant, "d").andExpect(jsonPath("$.code").value("RESEND_USED"));
    resend(first, tenant, "e").andExpect(jsonPath("$.code").value("RESEND_USED"));
    assertThat(actions("RESEND_NOTICE")).isEqualTo(2);
  }

  @Test
  void 첫_다시_보내기가_확인되지_않은_운영_원인으로_실패하면_더_보내지_않는다() throws Exception {
    UUID failed =
        notice(request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID first = resentId(resend(failed, tenant, "a").andExpect(status().isOk()));
    failWith(first, "OPERATIONAL_SUSPECTED");

    sentRequests(tenant).andExpect(jsonPath("$[0].resend").value(nullValue()));
    resend(first, tenant, "b")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("RESEND_USED"));
  }

  // #678 × #673: 모은 문자(한 통)로 실패해도 다시 보내기 자격·횟수는 통지(사슬)마다 따로다. 실제 자리·회원·기다리는 요청으로 본다

  @Test
  void 모은_문자가_실패한_뒤_a만_다시_보내도_b의_자격은_그대로이고_사슬마다_횟수를_센다() throws Exception {
    UUID ra = request("END_REQUEST", "TENANT");
    UUID rb = request("CLOSE_CONFIRM", "TENANT");
    UUID a = notice(ra, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID b = notice(rb, landlordParty, null, "REQUEST", "SMS", "FAILED");
    batch(a, a, b);
    failWith(a, "OPERATIONAL");
    failWith(b, "OPERATIONAL");

    // a만 다시 보낸다. b의 자격은 쓰지 않는다
    UUID a1 = resentId(resend(a, tenant, "a").andExpect(status().isOk()));
    assertThat(resendOf(rb)).isEqualTo(b.toString());

    // 다시 보낸 a1·b1이 새 물리 묶음(이끄는 통지 a1)으로 함께 나갔다가 실패했다. 원인은 묶음 모두 같다
    UUID b1 = resentId(resend(b, tenant, "b").andExpect(status().isOk()));
    batch(a1, a1, b1);
    failWith(a1, "OPERATIONAL");
    failWith(b1, "OPERATIONAL");

    // 첫 다시 보내기가 운영 원인으로 실패했으니 사슬마다 한 번 더. 묶음이 같아도 서로의 횟수를 쓰지 않는다
    UUID a2 = resentId(resend(a1, tenant, "c").andExpect(status().isOk()));
    assertThat(resendOf(rb)).isEqualTo(b1.toString());
    UUID b2 = resentId(resend(b1, tenant, "d").andExpect(status().isOk()));

    // 세 번째는 원인과 상관없이 없고, 지난 통지 ID로 돌아가도 막힌다
    failWith(a2, "OPERATIONAL");
    failWith(b2, "OPERATIONAL");
    List<UUID> old = List.of(a2, a1, a, b2, b1, b);
    for (int i = 0; i < old.size(); i++) {
      resend(old.get(i), tenant, "x" + i)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("RESEND_USED"));
    }
    assertThat(resendOf(ra)).isNull();
    assertThat(resendOf(rb)).isNull();
    assertThat(actions("RESEND_NOTICE")).isEqualTo(4);
  }

  @Test
  void 모은_다시_보내기가_확인되지_않은_운영_원인으로_실패하면_어느_사슬도_더_보내지_않는다() throws Exception {
    UUID ra = request("END_REQUEST", "TENANT");
    UUID rb = request("CLOSE_CONFIRM", "TENANT");
    UUID a = notice(ra, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID b = notice(rb, landlordParty, null, "REQUEST", "SMS", "FAILED");
    batch(a, a, b);
    UUID a1 = resentId(resend(a, tenant, "a").andExpect(status().isOk()));
    UUID b1 = resentId(resend(b, tenant, "b").andExpect(status().isOk()));
    batch(a1, a1, b1);
    failWith(a1, "OPERATIONAL_SUSPECTED");
    failWith(b1, "OPERATIONAL_SUSPECTED");

    List<UUID> old = List.of(a1, b1, a, b);
    for (int i = 0; i < old.size(); i++) {
      resend(old.get(i), tenant, "x" + i)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("RESEND_USED"));
    }
    assertThat(resendOf(ra)).isNull();
    assertThat(actions("RESEND_NOTICE")).isEqualTo(2);
  }

  @Test
  void 실패_원인은_최종_실패한_통지에만_남는다() {
    UUID sent =
        notice(
            request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "REQUESTED");

    assertThatThrownBy(() ->
            jdbc.update("UPDATE state.notice SET failure_cause = 'OPERATIONAL' WHERE id = ?", sent))
        .hasMessageContaining("ck_notice_failure_cause");
    assertThatThrownBy(() ->
            jdbc.update(
                "UPDATE state.notice SET status = 'FAILED', failed_at = now(), failure_cause ="
                    + " 'RECIPIENT' WHERE id = ?",
                sent))
        .hasMessageContaining("ck_notice_failure_cause");
  }

  @Test
  void 받는_측이나_당사자가_아닌_회원이나_없는_통지면_있는지_드러내지_않는다() throws Exception {
    UUID failed =
        notice(request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");

    resend(failed, landlord, "r").andExpect(status().isNotFound());
    resend(failed, member(null), "o").andExpect(status().isNotFound());
    resend(UUID.randomUUID(), tenant, "x").andExpect(status().isNotFound());
    // 응답 요청이 없는 통지(안내)도 다시 보내기 대상이 아니다
    UUID info = notice(null, landlordParty, null, "INFO", "SMS", "FAILED");
    resend(info, tenant, "i").andExpect(status().isNotFound());
    assertThat(actions("RESEND_NOTICE")).isZero();
  }

  @Test
  void 최종_실패가_아니거나_서비스_안_알림이면_INVALID_STATE다() throws Exception {
    UUID request = request("END_REQUEST", "TENANT");
    for (String[] c :
        List.of(
            new String[] {"SMS", "REQUESTED"},
            new String[] {"SMS", "SENT"},
            new String[] {"SMS", "DELIVERED"},
            new String[] {"SMS", "CANCELLED"},
            new String[] {"IN_APP", "FAILED"})) {
      UUID notice = notice(request, landlordParty, null, "REQUEST", c[0], c[1]);
      resend(notice, tenant, "s-" + c[0] + c[1])
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }
    assertThat(actions("RESEND_NOTICE")).isZero();
  }

  @Test
  void 요청이_기다리는_중이_아니거나_뒤에_만든_문자가_있으면_INVALID_STATE다() throws Exception {
    UUID answered = request("END_REQUEST", "TENANT");
    UUID failed = notice(answered, landlordParty, null, "REQUEST", "SMS", "FAILED");
    jdbc.update("UPDATE state.response_request SET status = 'ANSWERED' WHERE id = ?", answered);
    resend(failed, tenant, "ans").andExpect(jsonPath("$.code").value("INVALID_STATE"));

    // 재통지가 뒤에 나갔으면 보낸 측의 한 줄은 재통지다. 앞의 실패한 통지는 다시 보내지 않는다
    UUID waiting = request("AMOUNT_CONFIRM", "TENANT");
    UUID old = notice(waiting, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID renotify = notice(waiting, landlordParty, null, "RENOTIFY", "SMS", "FAILED");
    resend(old, tenant, "old").andExpect(jsonPath("$.code").value("INVALID_STATE"));
    // 재통지가 실패했으면 그것은 다시 보낼 수 있다(통지마다 한 번)
    resend(renotify, tenant, "renotify").andExpect(status().isOk());
  }

  @Test
  void 받는_회원이_서비스_안_알림을_이미_열었으면_문자를_또_보내지_않는다() throws Exception {
    UUID request = request("AMOUNT_CONFIRM", "TENANT");
    UUID failed = notice(request, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID inApp = notice(request, landlordParty, null, "REQUEST", "IN_APP", "REQUESTED");
    jdbc.update("UPDATE state.notice SET status = 'VIEWED', viewed_at = now() WHERE id = ?", inApp);

    resend(failed, tenant, "seen").andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(resendsOf(failed)).isZero();
  }

  @Test
  void 다시_보낸_통지_칸은_응답_요청의_문자_통지만_가리킨다() {
    UUID request = request("END_REQUEST", "TENANT");
    UUID failed = notice(request, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID inApp = notice(request, landlordParty, null, "REQUEST", "IN_APP", "REQUESTED");
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            jdbc.update(
                "UPDATE state.notice SET resend_of_notice_id = ? WHERE id = ?", failed, inApp))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    UUID first = notice(request, landlordParty, null, "REQUEST", "SMS", "REQUESTED");
    UUID second = notice(request, landlordParty, null, "REQUEST", "SMS", "REQUESTED");
    jdbc.update("UPDATE state.notice SET resend_of_notice_id = ? WHERE id = ?", failed, first);
    // 통지마다 한 번(부분 유니크)
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            jdbc.update(
                "UPDATE state.notice SET resend_of_notice_id = ? WHERE id = ?", failed, second))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  }

  @Test
  void 받는_회원이_문자를_끄거나_번호가_수신_거부거나_공유를_그만뒀으면_보내지_않는다() throws Exception {
    UUID failed =
        notice(
            request("AMOUNT_CONFIRM", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");

    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    resend(failed, tenant, "off").andExpect(jsonPath("$.code").value("INVALID_STATE"));
    jdbc.update("UPDATE state.member SET sms_enabled = true WHERE id = ?", landlord);

    jdbc.update(
        "INSERT INTO state.sms_opt_out (phone_hmac, created_at) VALUES (?, now())",
        phoneHmacs.phoneHmac(landlordPhone));
    resend(failed, tenant, "opted").andExpect(jsonPath("$.code").value("INVALID_STATE"));
    jdbc.update(
        "DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", phoneHmacs.phoneHmac(landlordPhone));

    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = now() WHERE id = ?",
        landlordParty);
    resend(failed, tenant, "stopped").andExpect(jsonPath("$.code").value("INVALID_STATE"));
    // 거주 종료 요청은 그만둔 사람도 답하므로 다시 보낸다(03 B)
    UUID end =
        notice(request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");
    resend(end, tenant, "end").andExpect(status().isOk());
    assertThat(actions("RESEND_NOTICE")).isEqualTo(1);
  }

  @Test
  void 초대한_자리는_링크가_살아_있으면_다시_보내고_다시_초대해_무효가_됐으면_보내지_않는다() throws Exception {
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL,"
            + " invite_phone = ? WHERE id = ?",
        phone(),
        landlordParty);
    UUID request = request("END_REQUEST", "TENANT");
    UUID live = link(landlordParty, false);
    UUID liveNotice = notice(request, landlordParty, live, "INVITE", "SMS", "FAILED");
    resend(liveNotice, tenant, "live").andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "SELECT link_id FROM state.notice WHERE resend_of_notice_id = ?",
                UUID.class,
                liveNotice))
        .isEqualTo(live);

    UUID other = request("AMOUNT_CONFIRM", "TENANT");
    UUID dead = link(landlordParty, true);
    UUID deadNotice = notice(other, landlordParty, dead, "INVITE", "SMS", "FAILED");
    resend(deadNotice, tenant, "dead").andExpect(jsonPath("$.code").value("INVALID_STATE"));
  }

  @Test
  void 동시에_다른_키로_눌러도_하나만_다시_보낸다() throws Exception {
    UUID failed =
        notice(request("END_REQUEST", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (String key : List.of("p1", "p2")) {
        Callable<Integer> call =
            () -> {
              start.await(5, TimeUnit.SECONDS);
              return resend(failed, tenant, key).andReturn().getResponse().getStatus();
            };
        results.add(pool.submit(call));
      }
      start.countDown();
      List<Integer> codes = new ArrayList<>();
      for (Future<Integer> f : results) {
        codes.add(f.get(30, TimeUnit.SECONDS));
      }
      assertThat(codes).containsExactlyInAnyOrder(200, 409);
    } finally {
      pool.shutdownNow();
    }
    assertThat(resendsOf(failed)).isEqualTo(1);
    assertThat(actions("RESEND_NOTICE")).isEqualTo(1);
  }

  @Test
  void 보낸_측이_공유를_그만둔_동안에는_pipeline이_막는다() throws Exception {
    UUID failed =
        notice(
            request("AMOUNT_CONFIRM", "TENANT"), landlordParty, null, "REQUEST", "SMS", "FAILED");
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = now() WHERE id = ?",
        tenantParty);

    resend(failed, tenant, "stopped-me")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SHARING_STOPPED"));
    assertThat(resendsOf(failed)).isZero();
    assertThat(actions("RESEND_NOTICE")).isZero();
  }

  @Test
  void 다시_보낸_문자가_닿으면_그때부터_기다림이_시작되고_원래_실패_통지는_근거가_아니다() throws Exception {
    UUID request = request("END_REQUEST", "TENANT");
    UUID failed = notice(request, landlordParty, null, "REQUEST", "SMS", "FAILED");
    UUID resent = resentId(resend(failed, tenant, "w"));
    // 실패한 통지만으로는 기다림이 없다(03 1-1 받지도 못한 사람을 미확인으로 몰지 않음)
    assertThat(firstNotifiedAt(request)).isNull();

    java.time.Instant at = java.time.Instant.parse("2026-11-30T03:00:00Z");
    reach(resent, at);

    assertThat(firstNotifiedAt(request)).isEqualTo(at);
    assertThat(
            jdbc.queryForObject(
                "SELECT renotify_due_at FROM state.response_request WHERE id = ?",
                java.sql.Timestamp.class,
                request))
        .isNotNull();
  }

  @Test
  void 실패한_재통지를_다시_보내면_재통지로_닿고_처음_기다림_시작은_그대로다() throws Exception {
    UUID request = request("AMOUNT_CONFIRM", "TENANT");
    java.time.Instant first = java.time.Instant.parse("2026-11-28T01:00:00Z");
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = ?, renotify_due_at = ? WHERE id = ?",
        java.sql.Timestamp.from(first),
        java.sql.Timestamp.from(first.plusSeconds(48 * 3600)),
        request);
    notice(request, landlordParty, null, "REQUEST", "SMS", "DELIVERED");
    UUID renotify = notice(request, landlordParty, null, "RENOTIFY", "SMS", "FAILED");
    UUID resent = resentId(resend(renotify, tenant, "rn"));
    assertThat(
            jdbc.queryForObject("SELECT kind FROM state.notice WHERE id = ?", String.class, resent))
        .isEqualTo("RENOTIFY");

    java.time.Instant at = java.time.Instant.parse("2026-11-30T05:00:00Z");
    reach(resent, at);

    // 재통지가 닿은 것으로 미확인 기한이 정해지고(03 1-4), 처음 기다림 시작은 바뀌지 않는다
    assertThat(firstNotifiedAt(request)).isEqualTo(first);
    assertThat(
            jdbc.queryForObject(
                "SELECT unconfirmed_due_at FROM state.response_request WHERE id = ?",
                java.sql.Timestamp.class,
                request))
        .isNotNull();
  }

  private UUID resentId(ResultActions result) throws Exception {
    String body = result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"noticeId\":\"([^\"]+)\".*", "$1"));
  }

  /** 전달 결과 조회가 하는 일(FirstRequestNoticeTest와 같음): 업체가 받은 뒤 닿았다. */
  private void reach(UUID noticeId, java.time.Instant at) {
    jdbc.update(
        "UPDATE state.notice SET status = 'SENT', sent_at = ?, next_poll_at = ?,"
            + " delivery_check_due_at = ? WHERE id = ?",
        java.sql.Timestamp.from(at.minusSeconds(60)),
        java.sql.Timestamp.from(at),
        java.sql.Timestamp.from(at.plusSeconds(3600)),
        noticeId);
    new org.springframework.transaction.support.TransactionTemplate(transactionManager)
        .executeWithoutResult(tx -> {
          waitStart.lockRoomOf(noticeId);
          waitStart.reached(notices.findById(noticeId).orElseThrow(), at);
        });
  }

  private java.time.Instant firstNotifiedAt(UUID request) {
    java.sql.Timestamp t =
        jdbc.queryForObject(
            "SELECT first_notified_at FROM state.response_request WHERE id = ?",
            java.sql.Timestamp.class,
            request);
    return t == null ? null : t.toInstant();
  }

  // ---- 준비물 ----

  private ResultActions resend(UUID noticeId, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/notices/{id}/resend", noticeId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key + "-" + room));
  }

  /** 다시 보낸 통지가 전달 결과 조회에서 그 원인으로 최종 실패했다. */
  private void failWith(UUID noticeId, String cause) {
    jdbc.update(
        "UPDATE state.notice SET status = 'FAILED', failed_at = now(), failure_cause = ?"
            + " WHERE id = ?",
        cause,
        noticeId);
  }

  /** 같은 실제 문자로 나간 통지들(이끄는 통지 ID를 묶음 ID로). */
  private void batch(UUID lead, UUID... members) {
    for (UUID m : members) {
      jdbc.update("UPDATE state.notice SET batch_lead_id = ? WHERE id = ?", lead, m);
    }
  }

  /** 보낸 쪽 목록에서 그 요청 줄의 [다시 보내기] 통지 ID, 없으면 null(목록과 실행은 같은 판단). */
  private String resendOf(UUID requestId) throws Exception {
    String body =
        sentRequests(tenant)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    List<String> found =
        com.jayway.jsonpath.JsonPath.read(body, "$[?(@.requestId == '" + requestId + "')].resend");
    assertThat(found).hasSize(1);
    return found.getFirst();
  }

  private int resendsOf(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.notice WHERE resend_of_notice_id = ?", Integer.class, noticeId);
  }

  private int actions(String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = ?",
        Integer.class,
        room,
        type);
  }

  private String statusOf(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT status FROM state.notice WHERE id = ?", String.class, noticeId);
  }

  private UUID request(String kind, String requestedBy) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.response_request (id, room_record_id, kind, requested_by_side, status,"
            + " created_at, version) VALUES (?, ?, ?, ?, 'WAITING', now(), 0)",
        id,
        room,
        kind,
        requestedBy);
    return id;
  }

  /** 통지 한 줄. 같은 요청의 통지는 넣은 순서대로 만든 시각이 늘어난다. */
  private UUID notice(
      UUID request, UUID recipient, UUID link, String kind, String channel, String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.notice
          (id, room_record_id, response_request_id, link_id, recipient_party_id, kind, channel, status,
           failed_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? = 'FAILED' THEN now() END,
                clock_timestamp(), 0)
        """,
        id,
        room,
        request,
        link,
        recipient,
        kind,
        channel,
        status,
        status);
    return id;
  }

  private UUID link(UUID party, boolean invalidated) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.link (id, room_record_id, party_id, issued_by_member_id, kind, token_hash,"
            + " invalidated_at, invalidated_reason, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'INVITE', ?, ?, ?, now(), 0)",
        id,
        room,
        party,
        tenant,
        UUID.randomUUID().toString(),
        invalidated ? java.sql.Timestamp.from(java.time.Instant.now()) : null,
        invalidated ? "REINVITED" : null);
    return id;
  }

  private UUID insertRoom() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
  }

  private UUID member(String phone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, sms_enabled, phone, phone_hmac, created_at, version)"
            + " VALUES (?, 'ACTIVE', true, ?, ?, CURRENT_TIMESTAMP, 0)",
        id,
        phone,
        phone == null ? null : phoneHmacs.phoneHmac(phone));
    return id;
  }

  private UUID seat(String side, UUID memberId, String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        status);
    return id;
  }

  private static String phone() {
    return "010" + String.format("%08d", (long) (Math.random() * 100_000_000L));
  }
}
