package com.chilsuitjo.back.member.service;

import static com.chilsuitjo.back.auth.rule.VerificationPurpose.RESET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.dto.IssuedCode;
import com.chilsuitjo.back.auth.dto.IssuedTokens;
import com.chilsuitjo.back.auth.service.AuthTokenService;
import com.chilsuitjo.back.auth.service.PhoneVerificationService;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.ResultActions;

/**
 * 비밀번호 변경(06 ACC-4a)·재설정(ACC-5b)의 "비밀번호가 바뀌었어요" 서비스 안 알림(03 L, #606). 변경과 같은 트랜잭션에 계정 알림 {@code
 * PASSWORD_CHANGED} 한 줄을 남기고, 바뀌지 않았으면 남기지 않으며, 알림 저장이 실패하면 변경도 되돌아간다. 문자는 D 발송기 몫이라 보지 않는다(#261).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PasswordChangedNoticeApiTest {

  private static final String OLD_PASSWORD = "homestamp123";
  private static final String NEW_PASSWORD = "newpass456";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AuthTokenService tokens;
  @Autowired private PhoneVerificationService verifications;
  @MockitoSpyBean private InAppNotifier inApp;

  private final List<UUID> created = new ArrayList<>();

  @BeforeEach
  void cleanCounters() {
    jdbc.update("DELETE FROM state.phone_verification");
    jdbc.update("DELETE FROM state.rate_counter");
  }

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
  void ACC_4a_비밀번호를_바꾸면_계정_알림이_한_줄_남는다() throws Exception {
    UUID memberId = member(newPhone());

    change(tokens.issue(memberId), OLD_PASSWORD, NEW_PASSWORD).andExpect(status().isNoContent());

    assertThat(notices(memberId))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("kind")).isEqualTo("SERVICE");
          assertThat(row.get("topic")).isEqualTo("PASSWORD_CHANGED");
          // 계정 알림: 호실·대상·요청·묶음이 없다
          assertThat(row.get("room_record_id")).isNull();
          assertThat(row.get("target_kind")).isNull();
          assertThat(row.get("response_request_id")).isNull();
          assertThat(row.get("group_key")).isNull();
        });
  }

  @Test
  void 현재_비밀번호가_틀리면_알림이_없다() throws Exception {
    UUID memberId = member(newPhone());

    expectProblem(
        change(tokens.issue(memberId), "wrong12345", NEW_PASSWORD), ErrorCode.PASSWORD_MISMATCH);

    assertThat(notices(memberId)).isEmpty();
  }

  @Test
  void ACC_5b_비밀번호를_재설정하면_계정_알림이_한_줄_남는다() throws Exception {
    String phone = newPhone();
    UUID memberId = member(phone);

    resetPassword(ticket(phone), NEW_PASSWORD).andExpect(status().isNoContent());

    assertThat(notices(memberId))
        .singleElement()
        .satisfies(row -> assertThat(row.get("topic")).isEqualTo("PASSWORD_CHANGED"));
  }

  @Test
  void ACC_5c_회원이_없는_번호의_재설정은_알림을_만들지_않는다() throws Exception {
    expectProblem(resetPassword(ticket(newPhone()), NEW_PASSWORD), ErrorCode.CODE_EXPIRED);

    verify(spy(), never()).notify(any());
  }

  @Test
  void 알림_저장이_실패하면_변경과_토큰_폐기가_되돌아간다() throws Exception {
    UUID memberId = member(newPhone());
    IssuedTokens here = tokens.issue(memberId);
    tokens.issue(memberId);
    AtomicBoolean saved = failAfterSave();

    change(here, OLD_PASSWORD, NEW_PASSWORD).andExpect(status().is5xxServerError());

    assertThat(saved).isTrue();
    assertThat(notices(memberId)).isEmpty();
    assertThat(passwordMatches(memberId, OLD_PASSWORD)).isTrue();
    assertThat(activeFamilies(memberId)).isEqualTo(2);
  }

  @Test
  void 알림_저장이_실패하면_재설정과_표_쓰기가_되돌아간다() throws Exception {
    String phone = newPhone();
    UUID memberId = member(phone);
    tokens.issue(memberId);
    String ticket = ticket(phone);
    AtomicBoolean saved = failAfterSave();

    resetPassword(ticket, NEW_PASSWORD).andExpect(status().is5xxServerError());

    assertThat(saved).isTrue();
    assertThat(notices(memberId)).isEmpty();
    assertThat(passwordMatches(memberId, OLD_PASSWORD)).isTrue();
    assertThat(activeFamilies(memberId)).isOne();
    // 표도 쓰지 않은 채로 남아 같은 표로 다시 재설정되고, 그때 알림이 하나 생긴다(ACC-1f)
    reset(spy());
    resetPassword(ticket, NEW_PASSWORD).andExpect(status().isNoContent());
    assertThat(notices(memberId)).hasSize(1);
  }

  /** 실제 저장을 끝낸 뒤 던져서, 뒤의 "없음"이 실행 안 됨이 아니라 롤백임을 본다(가입 테스트와 같음). */
  private AtomicBoolean failAfterSave() {
    AtomicBoolean saved = new AtomicBoolean();
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              saved.set(true);
              throw new IllegalStateException("알림 저장 뒤 실패");
            })
        .when(spy())
        .notify(any());
    return saved;
  }

  /** 스파이는 트랜잭션 프록시 안쪽에 있다. 프록시로 스텁하면 {@code MANDATORY}에 걸리므로 안쪽 스파이에 직접 스텁한다. */
  private InAppNotifier spy() {
    return AopTestUtils.getUltimateTargetObject(inApp);
  }

  private List<Map<String, Object>> notices(UUID memberId) {
    return jdbc.queryForList(
        "SELECT kind, topic, room_record_id, target_kind, response_request_id, group_key"
            + " FROM state.in_app_notification WHERE member_id = ?",
        memberId);
  }

  private boolean passwordMatches(UUID memberId, String password) {
    String hash =
        jdbc.queryForObject(
            "SELECT password_hash FROM state.member WHERE id = ?", String.class, memberId);
    return passwordEncoder.matches(password, hash);
  }

  private Integer activeFamilies(UUID memberId) {
    return jdbc.queryForObject(
        "SELECT count(DISTINCT family_id) FROM state.refresh_token"
            + " WHERE member_id = ? AND revoked_at IS NULL",
        Integer.class,
        memberId);
  }

  private ResultActions change(IssuedTokens device, String current, String next) throws Exception {
    return mvc.perform(
        post("/api/me/password")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + device.accessToken())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"currentPassword\":\"%s\",\"newPassword\":\"%s\"}".formatted(current, next)));
  }

  private ResultActions resetPassword(String ticket, String next) throws Exception {
    return mvc.perform(
        post("/api/auth/reset-password")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"verificationTicket\":\"%s\",\"newPassword\":\"%s\"}".formatted(ticket, next)));
  }

  private String ticket(String phone) {
    IssuedCode code = verifications.issue(phone, RESET);
    return verifications.verify(code.verificationId(), code.code()).ticket();
  }

  private UUID member(String phone) {
    UUID id = UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO state.member (id, email, password_hash, display_name, phone,"
            + " phone_verified_at, status, created_at, version)"
            + " VALUES (?, ?, ?, '정서윤', ?, ?, 'ACTIVE', ?, 0)",
        id,
        "pw-" + id + "@example.com",
        passwordEncoder.encode(OLD_PASSWORD),
        phone,
        now,
        now);
    created.add(id);
    return id;
  }

  private static void expectProblem(ResultActions result, ErrorCode code) throws Exception {
    result
        .andExpect(status().is(code.status().value()))
        .andExpect(jsonPath("$.code").value(code.name()));
  }

  /** {@code ux_member_phone}에 걸리지 않게 테스트마다 다른 번호. */
  private static String newPhone() {
    return "010%08d".formatted(ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
