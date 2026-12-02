package com.chilsuitjo.back.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.service.LoginGate;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 로그인 동시 처리 제한(#833 B)을 실제 로그인 API로 본다. 동시 1·대기 1로 띄우고 비밀번호 확인을 멈춰 두어, 확인 중인 로그인과 자리를 기다리는 로그인이 DB
 * 커넥션을 쥐지 않는지, 대기 자리를 넘은 로그인이 {@code 503 SERVER_BUSY} + {@code Retry-After}로 바로 거절되는지 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "login.concurrency.max=1",
      "login.concurrency.queue=1",
      "login.concurrency.wait=10s"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginGateApiTest {

  private static final String ORIGIN = "http://localhost:5173";
  private static final String PASSWORD = "homestamp123";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private LoginGate gate;
  @MockitoSpyBean private PasswordEncoder passwordEncoder;

  private final List<UUID> created = new ArrayList<>();

  @AfterEach
  void clean() {
    for (UUID id : created) {
      jdbc.update("DELETE FROM state.refresh_token WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.member WHERE id = ?", id);
    }
  }

  @Test
  void 확인_중인_로그인과_기다리는_로그인은_커넥션을_쥐지_않고_넘친_로그인은_503_SERVER_BUSY() throws Exception {
    String first = newEmail();
    String second = newEmail();
    String third = newEmail();
    activeMember(first);
    activeMember(second);
    activeMember(third);

    CountDownLatch checking = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            call -> {
              checking.countDown();
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return call.callRealMethod();
            })
        .when(passwordEncoder)
        .matches(any(), any());

    CompletableFuture<MvcResult> inCheck = CompletableFuture.supplyAsync(() -> login(first));
    assertThat(checking.await(10, TimeUnit.SECONDS)).isTrue();
    CompletableFuture<MvcResult> waiting = CompletableFuture.supplyAsync(() -> login(second));
    for (int i = 0; i < 200 && gate.waiting() < 1; i++) {
      Thread.sleep(10);
    }
    assertThat(gate.waiting()).isEqualTo(1);

    // 하나는 비밀번호 확인 중, 하나는 자리를 기다리는 중: 둘 다 커넥션을 쥐지 않는다
    HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
    for (int i = 0; i < 10; i++) {
      assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
      Thread.sleep(20);
    }

    // 대기 자리(1)도 찼으니 셋째는 기다리지 않고 거절된다. 이메일이 있는지와 상관없는 같은 답이다
    mvc.perform(loginRequest(third))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(jsonPath("$.code").value("SERVER_BUSY"))
        .andExpect(jsonPath("$.status").value(503))
        .andExpect(jsonPath("$.detail").isString());
    mvc.perform(loginRequest(newEmail()))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVER_BUSY"));

    release.countDown();
    assertThat(inCheck.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
    assertThat(waiting.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
    assertThat(gate.waiting()).isZero();
  }

  private MvcResult login(String email) {
    try {
      return mvc.perform(loginRequest(email)).andReturn();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
      loginRequest(String email) {
    return post("/api/auth/login")
        .header("Origin", ORIGIN)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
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
    return "login-gate-" + UUID.randomUUID() + "@example.test";
  }
}
