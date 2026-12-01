package com.chilsuitjo.back.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.dto.IssuedTokens;
import com.chilsuitjo.back.auth.repository.PasswordCheckQuotaRepository;
import com.chilsuitjo.back.auth.service.AuthTokenService;
import com.chilsuitjo.back.auth.service.PasswordCheckLimit;
import com.chilsuitjo.back.auth.service.PasswordCheckQuotaCleanup;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 현재 비밀번호 확인 횟수 제한(06 0-1 {@code password.check.daily.member}, #269). 비밀번호 변경({@code POST
 * /api/me/password})과 탈퇴({@code POST /api/me/withdraw})를 합쳐 회원마다 하루에 세고, 맞았든 틀렸든 센다. 회원마다 새로 만들어 다른
 * 테스트와 줄이 겹치지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PasswordCheckLimitApiTest {

  private static final String PASSWORD = "homestamp123";
  private static final String WRONG = "wrong-pass1";
  private static final String NEW_PASSWORD = "newpass456";

  @Autowired private MockMvc mvc;
  @Autowired private AuthTokenService tokens;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PasswordCheckQuotaCleanup cleanup;
  @Autowired private Clock clock;

  @Value("${app.zone}")
  private ZoneId zone;

  @Value("${password.check.daily.member}")
  private int limit;

  private final List<UUID> created = new ArrayList<>();
  private final List<String> extraKeys = new ArrayList<>();

  @AfterEach
  void removeMembers() {
    for (UUID id : created) {
      jdbc.update("DELETE FROM state.rate_counter WHERE counter_key = ?", "pw-check:" + id);
      // 비밀번호가 바뀌면 PASSWORD_CHANGED 알림이 남는다(#606). 회원을 지우기 전에 지운다
      jdbc.update("DELETE FROM state.in_app_notification WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.refresh_token WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.member WHERE id = ?", id);
    }
    for (String key : extraKeys) {
      jdbc.update("DELETE FROM state.rate_counter WHERE counter_key = ?", key);
    }
  }

  @Test
  void 기본_한도는_하루_10번이다() {
    assertThat(limit).isEqualTo(10);
  }

  @Test
  void 한도까지는_PASSWORD_MISMATCH이고_넘으면_맞는_비밀번호도_429와_Retry_After() throws Exception {
    UUID me = member();
    IssuedTokens device = tokens.issue(me);
    for (int i = 0; i < limit; i++) {
      expectProblem(change(device, WRONG), ErrorCode.PASSWORD_MISMATCH);
    }

    MvcResult limited = expectProblem(change(device, PASSWORD), ErrorCode.RATE_LIMITED).andReturn();

    long retryAfter = Long.parseLong(limited.getResponse().getHeader(HttpHeaders.RETRY_AFTER));
    Instant nextDay = today().plusDays(1).atStartOfDay(zone).toInstant();
    long expected = Duration.between(clock.instant(), nextDay).toSeconds();
    assertThat(retryAfter).isBetween(Math.max(1, expected - 5), expected + 1);
    assertThat(passwordMatches(me, PASSWORD)).isTrue();
    assertThat(count(me, today())).isEqualTo(limit);
  }

  @Test
  void 맞은_확인도_센다() throws Exception {
    UUID me = member();
    IssuedTokens device = tokens.issue(me);
    setCount(me, today(), limit - 1);

    change(device, PASSWORD).andExpect(status().isNoContent());

    assertThat(count(me, today())).isEqualTo(limit);
    expectProblem(change(device, NEW_PASSWORD), ErrorCode.RATE_LIMITED);
  }

  @Test
  void 비밀번호_변경과_탈퇴는_한도를_함께_쓴다() throws Exception {
    UUID me = member();
    IssuedTokens device = tokens.issue(me);
    for (int i = 0; i < limit - 1; i++) {
      expectProblem(change(device, WRONG), ErrorCode.PASSWORD_MISMATCH);
    }
    expectProblem(withdraw(device, WRONG), ErrorCode.PASSWORD_MISMATCH);

    expectProblem(withdraw(device, PASSWORD), ErrorCode.RATE_LIMITED)
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    assertThat(memberStatus(me)).isEqualTo("ACTIVE");
    expectProblem(change(device, PASSWORD), ErrorCode.RATE_LIMITED);
  }

  @Test
  void 본문_없는_탈퇴도_센다() throws Exception {
    UUID me = member();
    IssuedTokens device = tokens.issue(me);

    expectProblem(
        mvc.perform(
            post("/api/me/withdraw")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + device.accessToken())),
        ErrorCode.PASSWORD_MISMATCH);

    assertThat(count(me, today())).isOne();
  }

  @Test
  void 요청_검사나_토큰에서_먼저_막힌_요청은_세지_않는다() throws Exception {
    UUID me = member();
    IssuedTokens device = tokens.issue(me);

    // 새 비밀번호가 규칙에 어긋나면 컨트롤러 검사(@Valid)에서 끝나 확인까지 가지 않는다
    expectProblem(
        mvc.perform(
            post("/api/me/password")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + device.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"currentPassword\":\"%s\",\"newPassword\":\"short\"}".formatted(PASSWORD))),
        ErrorCode.VALIDATION_FAILED);
    // 토큰이 없으면 누구의 확인인지 모르므로 세지 않는다
    expectProblem(
        mvc.perform(
            post("/api/me/withdraw")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"%s\"}".formatted(PASSWORD))),
        ErrorCode.LOGIN_REQUIRED);

    assertThat(count(me, today())).isZero();
  }

  @Test
  void 다른_회원은_막히지_않는다() throws Exception {
    UUID me = member();
    setCount(me, today(), limit);
    UUID other = member();

    expectProblem(change(tokens.issue(me), PASSWORD), ErrorCode.RATE_LIMITED);
    change(tokens.issue(other), PASSWORD).andExpect(status().isNoContent());
  }

  @Test
  void 어제_한도를_다_썼어도_오늘은_다시_된다() throws Exception {
    UUID me = member();
    setCount(me, today().minusDays(1), limit);

    change(tokens.issue(me), PASSWORD).andExpect(status().isNoContent());

    assertThat(count(me, today())).isOne();
  }

  @Test
  void 동시에_몰려와도_한도를_넘게_확인하지_않는다() throws Exception {
    UUID me = member();
    IssuedTokens device = tokens.issue(me);
    int requests = limit * 2;
    ExecutorService pool = Executors.newFixedThreadPool(requests);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < requests; i++) {
        Callable<Integer> call =
            () -> {
              start.await(30, TimeUnit.SECONDS);
              return change(device, WRONG).andReturn().getResponse().getStatus();
            };
        results.add(pool.submit(call));
      }
      start.countDown();

      int mismatched = 0;
      int limited = 0;
      for (Future<Integer> result : results) {
        int code = result.get(60, TimeUnit.SECONDS);
        if (code == 400) {
          mismatched++;
        } else if (code == 429) {
          limited++;
        }
      }
      assertThat(mismatched).isEqualTo(limit);
      assertThat(limited).isEqualTo(requests - limit);
      assertThat(count(me, today())).isEqualTo(limit);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void 정리는_어제보다_앞_날짜의_확인_횟수_줄만_지운다() {
    UUID me = member();
    LocalDate today = today();
    setCount(me, today.minusDays(2), 3);
    setCount(me, today.minusDays(1), 2);
    setCount(me, today, 1);
    String smsKey = "sms-member:" + UUID.randomUUID();
    extraKeys.add(smsKey);
    jdbc.update(
        "INSERT INTO state.rate_counter (counter_key, window_date, count) VALUES (?, ?, 1)",
        smsKey,
        today.minusDays(2));

    assertThat(cleanup.purge()).isGreaterThanOrEqualTo(1);

    assertThat(count(me, today.minusDays(2))).isZero();
    assertThat(count(me, today.minusDays(1))).isEqualTo(2);
    assertThat(count(me, today)).isOne();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.rate_counter WHERE counter_key = ?",
                Integer.class,
                smsKey))
        .isOne();
  }

  @Test
  void 한도가_1보다_작으면_시작하지_않는다(@Autowired PlatformTransactionManager manager) {
    PasswordCheckQuotaRepository quota = new PasswordCheckQuotaRepository(null);
    assertThatThrownBy(() -> new PasswordCheckLimit(quota, manager, clock, zone, 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("password.check.daily.member");
  }

  private LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), zone);
  }

  private ResultActions change(IssuedTokens device, String current) throws Exception {
    return mvc.perform(
        post("/api/me/password")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + device.accessToken())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"currentPassword\":\"%s\",\"newPassword\":\"%s\"}"
                    .formatted(current, NEW_PASSWORD)));
  }

  private ResultActions withdraw(IssuedTokens device, String password) throws Exception {
    return mvc.perform(
        post("/api/me/withdraw")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + device.accessToken())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"password\":\"%s\"}".formatted(password)));
  }

  private void setCount(UUID memberId, LocalDate day, int count) {
    jdbc.update(
        "INSERT INTO state.rate_counter (counter_key, window_date, count) VALUES (?, ?, ?)",
        "pw-check:" + memberId,
        day,
        count);
  }

  private int count(UUID memberId, LocalDate day) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(count), 0) FROM state.rate_counter"
            + " WHERE counter_key = ? AND window_date = ?",
        Integer.class,
        "pw-check:" + memberId,
        day);
  }

  private boolean passwordMatches(UUID memberId, String password) {
    String hash =
        jdbc.queryForObject(
            "SELECT password_hash FROM state.member WHERE id = ?", String.class, memberId);
    return passwordEncoder.matches(password, hash);
  }

  private String memberStatus(UUID memberId) {
    return jdbc.queryForObject(
        "SELECT status FROM state.member WHERE id = ?", String.class, memberId);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO state.member (id, email, password_hash, display_name, phone,"
            + " phone_verified_at, status, created_at, version)"
            + " VALUES (?, ?, ?, '정서윤', ?, ?, 'ACTIVE', ?, 0)",
        id,
        "pw-check-" + id + "@example.com",
        passwordEncoder.encode(PASSWORD),
        "010%08d".formatted(ThreadLocalRandom.current().nextInt(100_000_000)),
        now,
        now);
    created.add(id);
    return id;
  }

  private static ResultActions expectProblem(ResultActions result, ErrorCode code)
      throws Exception {
    return result
        .andExpect(status().is(code.status().value()))
        .andExpect(jsonPath("$.code").value(code.name()));
  }
}
