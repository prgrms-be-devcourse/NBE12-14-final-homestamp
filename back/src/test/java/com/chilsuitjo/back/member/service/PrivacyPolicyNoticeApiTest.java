package com.chilsuitjo.back.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.dto.IssuedCode;
import com.chilsuitjo.back.auth.rule.VerificationPurpose;
import com.chilsuitjo.back.auth.service.AuthTokenService;
import com.chilsuitjo.back.auth.service.PhoneVerificationService;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 06 CONS-4c 처리방침만 바뀌면 알리기만 한다(#332, decisions 2026-11-29). 지금 판을 {@code 2026-12-01}로 두고, 회원은 DB
 * 기본값 {@code v1}(옛 판)으로 넣는다. 로그인·재발급이 커밋된 뒤 따로 연 트랜잭션에서 알린 판을 바꾸고 알림을 남기며, 알림이 실패하면 둘 다 되돌아가고 인증은
 * 성공한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = "terms.version.privacy-policy=" + PrivacyPolicyNoticeApiTest.NEW_VERSION)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PrivacyPolicyNoticeApiTest {

  static final String NEW_VERSION = "2026-12-01";
  private static final String ORIGIN = "http://localhost:5173";
  private static final String PASSWORD = "homestamp123";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AuthTokenService tokens;
  @Autowired private PrivacyPolicyNotices notices;
  @Autowired private PhoneVerificationService verifications;
  @MockitoSpyBean private InAppNotifier inApp;

  private final List<UUID> created = new ArrayList<>();

  @AfterEach
  void clean() {
    reset(spy());
    for (UUID id : created) {
      jdbc.update("DELETE FROM state.in_app_notification WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.refresh_token WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.member WHERE id = ?", id);
    }
  }

  @Test
  void CONS_4c_처리방침_새_판_뒤_로그인하면_서비스_안내_알림_하나_행동은_막지_않는다() throws Exception {
    String email = newEmail();
    UUID member = member(email);

    mvc.perform(login(email)).andExpect(status().isOk());

    assertThat(policyNotices(member)).isEqualTo(1);
    assertThat(notifiedVersion(member)).isEqualTo(NEW_VERSION);
    assertThat(
            jdbc.queryForObject(
                "SELECT kind || '|' || coalesce(room_record_id::text, '-') || '|' ||"
                    + " coalesce(target_id::text, '-') FROM state.in_app_notification WHERE"
                    + " member_id = ?",
                String.class,
                member))
        .isEqualTo("SERVICE|-|-");

    // 다시 로그인해도 늘지 않는다
    mvc.perform(login(email)).andExpect(status().isOk());
    assertThat(policyNotices(member)).isEqualTo(1);
  }

  @Test
  void CONS_4c_재발급에서도_알리고_두_번째부터는_알리지_않는다() throws Exception {
    UUID member = member(newEmail());
    String refreshToken = tokens.issue(member).refreshToken();

    String next =
        refreshCookie(
            mvc.perform(refresh(refreshToken))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getHeader(HttpHeaders.SET_COOKIE));
    assertThat(policyNotices(member)).isEqualTo(1);

    mvc.perform(refresh(next)).andExpect(status().isOk());
    assertThat(policyNotices(member)).isEqualTo(1);
  }

  @Test
  void CONS_4c_유예_안에_같은_토큰으로_다시_재발급해도_알림은_하나() throws Exception {
    UUID member = member(newEmail());
    String refreshToken = tokens.issue(member).refreshToken();

    mvc.perform(refresh(refreshToken)).andExpect(status().isOk());
    mvc.perform(refresh(refreshToken)).andExpect(status().isOk());

    assertThat(policyNotices(member)).isEqualTo(1);
  }

  @Test
  void CONS_4c_재발급이_거절되면_알리지_않고_판도_그대로다() throws Exception {
    UUID member = member(newEmail());
    String refreshToken = tokens.issue(member).refreshToken();
    // 재발급으로 폐기된 것이 아닌(대신 받은 토큰이 없는) 폐기 토큰이 오면 재사용으로 보고 묶음을 폐기한다(ACC-2c)
    jdbc.update("UPDATE state.refresh_token SET revoked_at = now() WHERE member_id = ?", member);

    mvc.perform(refresh(refreshToken)).andExpect(status().isUnauthorized());

    assertThat(policyNotices(member)).isZero();
    assertThat(notifiedVersion(member)).isEqualTo("v1");
  }

  @Test
  void CONS_4c_알린_판이_지금_판이면_알리지_않는다() throws Exception {
    String email = newEmail();
    UUID member = member(email);
    jdbc.update(
        "UPDATE state.member SET privacy_policy_notified_version = ? WHERE id = ?",
        NEW_VERSION,
        member);

    mvc.perform(login(email)).andExpect(status().isOk());

    assertThat(policyNotices(member)).isZero();
  }

  @Test
  void CONS_4c_알림_저장이_실패하면_판_기록도_되돌아가고_로그인은_200_다음_로그인에_하나() throws Exception {
    String email = newEmail();
    UUID member = member(email);
    doThrow(new IllegalStateException("알림 저장 실패")).when(spy()).notify(any());

    mvc.perform(login(email)).andExpect(status().isOk());

    assertThat(policyNotices(member)).isZero();
    assertThat(notifiedVersion(member)).isEqualTo("v1");

    reset(spy());
    mvc.perform(login(email)).andExpect(status().isOk());
    assertThat(policyNotices(member)).isEqualTo(1);
    assertThat(notifiedVersion(member)).isEqualTo(NEW_VERSION);
  }

  @Test
  void CONS_4c_같은_회원이_동시에_두_번_로그인해도_알림은_하나() throws Exception {
    String email = newEmail();
    UUID member = member(email);
    CountDownLatch start = new CountDownLatch(1);
    Callable<Integer> call =
        () -> {
          start.await();
          return mvc.perform(login(email)).andReturn().getResponse().getStatus();
        };
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Integer> a = pool.submit(call);
      Future<Integer> b = pool.submit(call);
      start.countDown();
      assertThat(List.of(a.get(), b.get())).containsOnly(200);
    } finally {
      pool.shutdownNow();
    }

    assertThat(policyNotices(member)).isEqualTo(1);
  }

  @Test
  void CONS_4c_탈퇴한_회원에게는_알리지_않는다() {
    UUID member = member(newEmail());
    jdbc.update(
        "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = now(), email = NULL,"
            + " password_hash = NULL, display_name = NULL WHERE id = ?",
        member);

    notices.notifyIfChanged(member);

    assertThat(policyNotices(member)).isZero();
    assertThat(notifiedVersion(member)).isEqualTo("v1");
  }

  @Test
  void CONS_4c_가입하면_지금_판을_본_것으로_적어_로그인해도_알리지_않는다() throws Exception {
    // 가입 화면에 지금 처리방침이 있다(06 S-01 ③). 가입 테스트처럼 회원은 지우지 않는다(확인 기록은 지울 수 없는 표)
    String email = newEmail();
    String phone = "010%08d".formatted(ThreadLocalRandom.current().nextInt(100_000_000));
    IssuedCode code = verifications.issue(phone, VerificationPurpose.SIGNUP);
    String ticket = verifications.verify(code.verificationId(), code.code()).ticket();
    String body =
        ("{\"email\":\"%s\",\"password\":\"%s\",\"displayName\":\"정서윤\",\"verificationTicket\":\"%s\","
                + "\"ageConfirmed\":true,\"ageTextVersion\":\"v1\",\"termsAgreed\":true,"
                + "\"termsTextVersion\":\"v1\",\"privacyNoticeAcknowledged\":true,"
                + "\"privacyNoticeTextVersion\":\"2026-12-07\"}")
            .formatted(email, PASSWORD, ticket);
    String response =
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID member = UUID.fromString(JsonPath.read(response, "$.id"));

    assertThat(notifiedVersion(member)).isEqualTo(NEW_VERSION);
    mvc.perform(login(email)).andExpect(status().isOk());
    assertThat(policyNotices(member)).isZero();
  }

  private UUID member(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, email, password_hash, display_name, status, created_at,"
            + " version) VALUES (?, ?, ?, '서윤', 'ACTIVE', ?, 0)",
        id,
        email,
        passwordEncoder.encode(PASSWORD),
        Timestamp.from(Instant.now()));
    created.add(id);
    return id;
  }

  /** 스파이는 트랜잭션 프록시 안쪽에 있다. 프록시로 스텁하면 {@code MANDATORY}에 걸리므로 안쪽 스파이에 직접 스텁한다. */
  private InAppNotifier spy() {
    return AopTestUtils.getUltimateTargetObject(inApp);
  }

  private int policyNotices(UUID member) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.in_app_notification WHERE member_id = ? AND topic ="
            + " 'PRIVACY_POLICY_CHANGED'",
        Integer.class,
        member);
  }

  private String notifiedVersion(UUID member) {
    return jdbc.queryForObject(
        "SELECT privacy_policy_notified_version FROM state.member WHERE id = ?",
        String.class,
        member);
  }

  private static String newEmail() {
    return "policy-" + UUID.randomUUID() + "@example.com";
  }

  private static MockHttpServletRequestBuilder login(String email) {
    String body = "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD);
    return post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static MockHttpServletRequestBuilder refresh(String refreshToken) {
    return post("/api/auth/refresh")
        .header(HttpHeaders.ORIGIN, ORIGIN)
        .cookie(new Cookie("refresh_token", refreshToken));
  }

  private static String refreshCookie(String setCookie) {
    assertThat(setCookie).isNotNull();
    return setCookie.substring("refresh_token=".length(), setCookie.indexOf(';'));
  }
}
