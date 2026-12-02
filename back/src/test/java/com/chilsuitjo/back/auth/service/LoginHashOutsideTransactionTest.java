package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.dto.LoginRequest;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 로그인의 비밀번호 확인(BCrypt, 약 50ms)은 DB 커넥션을 쥐지 않은 채 돈다(#833 측정: 트랜잭션 안에서 돌면 커넥션 풀 10개가 로그인 한계를 정하고,
 * 로그인이 몰리면 다른 API도 커넥션을 기다린다). 확인하는 순간 트랜잭션도, 스레드에 묶인 커넥션·EntityManager도 없어야 한다.
 *
 * <p>확인과 발급 사이의 비밀번호 변경·재설정(#262)은 {@code PasswordControllerTest}가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class LoginHashOutsideTransactionTest {

  private static final String PASSWORD = "homestamp123";

  @Autowired private LoginService logins;
  @Autowired private JdbcTemplate jdbc;
  @MockitoSpyBean private PasswordEncoder passwordEncoder;

  private final List<UUID> created = new ArrayList<>();
  private final List<String> seenWhileMatching = new ArrayList<>();

  @BeforeEach
  void recordTransactionStateWhileMatching() {
    doAnswer(
            call -> {
              seenWhileMatching.add(
                  "tx="
                      + TransactionSynchronizationManager.isActualTransactionActive()
                      + " resources="
                      + TransactionSynchronizationManager.getResourceMap().size());
              return call.callRealMethod();
            })
        .when(passwordEncoder)
        .matches(any(), any());
  }

  @AfterEach
  void clean() {
    for (UUID id : created) {
      jdbc.update("DELETE FROM state.refresh_token WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.member WHERE id = ?", id);
    }
  }

  @Test
  void 맞는_비밀번호는_커넥션_없이_확인하고_토큰을_준다() {
    String email = newEmail();
    activeMember(email);

    assertThat(logins.login(new LoginRequest(email, PASSWORD)).refreshToken()).isNotBlank();
    assertThat(seenWhileMatching).containsExactly("tx=false resources=0");
  }

  @Test
  void 틀린_비밀번호도_커넥션_없이_확인한다() {
    String email = newEmail();
    activeMember(email);

    assertLoginFailed(email, "wrong-password");
    assertThat(seenWhileMatching).containsExactly("tx=false resources=0");
  }

  @Test
  void 없는_이메일의_가짜_해시_비교도_커넥션_없이_한다() {
    assertLoginFailed(newEmail(), PASSWORD);
    assertThat(seenWhileMatching).containsExactly("tx=false resources=0");
  }

  private void assertLoginFailed(String email, String password) {
    assertThatThrownBy(() -> logins.login(new LoginRequest(email, password)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.LOGIN_FAILED));
  }

  private void activeMember(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, email, password_hash, display_name, status, created_at,"
            + " version) VALUES (?, ?, ?, '로그인', 'ACTIVE', ?, 0)",
        id,
        email,
        passwordEncoder.encode(PASSWORD),
        Timestamp.from(Instant.now()));
    created.add(id);
  }

  private static String newEmail() {
    return "login-tx-" + UUID.randomUUID() + "@example.test";
  }
}
