package com.chilsuitjo.back.global.config;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 앱 연결 풀의 잠금 대기·문장 실행 제한(#570). 실제 PostgreSQL 연결에 제한이 걸리고, 같은 호실을 다른 트랜잭션이 잠근 채면 제한 시간 뒤 {@code 503
 * TRY_AGAIN}으로 답하며 아무것도 남지 않고, 같은 키로 다시 보내면 처음처럼 실행되는지 본다. 테스트가 빨리 끝나게 잠금 대기만 짧게 둔다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "app.db.lock-timeout=300ms")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DbTimeoutApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private MeterRegistry meters;

  private UUID member;
  private UUID room;

  @BeforeEach
  void setUp() throws Exception {
    member = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        member);
    String region =
        jdbc.queryForObject(
            "SELECT code FROM state.region WHERE active ORDER BY code LIMIT 1", String.class);
    String created =
        mvc.perform(
                post("/api/rooms")
                    .with(loginAs(member))
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"side\":\"TENANT\",\"regionCode\":\""
                            + region
                            + "\",\"alias\":\"잠금 시험\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    room = UUID.fromString(created.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  @Test
  void 앱_연결에는_두_제한이_걸려_있다() {
    assertThat(jdbc.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("300ms");
    assertThat(jdbc.queryForObject("SHOW statement_timeout", String.class)).isEqualTo("15s");
  }

  @Test
  void 다른_트랜잭션이_호실을_잠근_채면_TRY_AGAIN이고_아무것도_남지_않으며_같은_키로_다시_하면_된다() throws Exception {
    String key = UUID.randomUUID().toString();
    long actionsBefore = actions();
    int partsBefore = parts();

    try (Connection holder = dataSource.getConnection()) {
      holder.setAutoCommit(false);
      try (PreparedStatement lock =
          holder.prepareStatement("SELECT id FROM state.room_record WHERE id = ? FOR UPDATE")) {
        lock.setObject(1, room);
        lock.executeQuery().close();
      }

      // pipeline이 같은 호실 행을 FOR UPDATE로 잠그려다 lock_timeout(300ms)에 걸린다
      addPart(key)
          .andExpect(status().isServiceUnavailable())
          .andExpect(header().string("Retry-After", "1"))
          .andExpect(jsonPath("$.code").value("TRY_AGAIN"));

      holder.rollback();
    }

    // 트랜잭션이 통째로 되돌아가 행동 기록·부위·멱등 키가 남지 않았다
    assertThat(actions()).isEqualTo(actionsBefore);
    assertThat(parts()).isEqualTo(partsBefore);

    addPart(key)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist("Idempotent-Replayed"));
    assertThat(actions()).isEqualTo(actionsBefore + 1);
    assertThat(parts()).isEqualTo(partsBefore + 1);
  }

  @Test
  void 호실_잠금_대기를_결과별로_재고_상한을_넘긴_대기도_남긴다() throws Exception {
    // #814: 한 호실 몰림에서 같은 호실 요청이 호실 잠금에서 얼마나 기다리는지
    Timer acquired =
        meters.get("homestamp.action.room.lock.wait").tag("result", "acquired").timer();
    Timer failed = meters.get("homestamp.action.room.lock.wait").tag("result", "failed").timer();
    long acquiredBefore = acquired.count();
    long failedBefore = failed.count();
    double failedWaitBefore = failed.totalTime(TimeUnit.MILLISECONDS);
    String key = UUID.randomUUID().toString();

    try (Connection holder = dataSource.getConnection()) {
      holder.setAutoCommit(false);
      try (PreparedStatement lock =
          holder.prepareStatement("SELECT id FROM state.room_record WHERE id = ? FOR UPDATE")) {
        lock.setObject(1, room);
        lock.executeQuery().close();
      }
      addPart(key).andExpect(status().isServiceUnavailable());
      holder.rollback();
    }
    addPart(key).andExpect(status().isCreated());

    assertThat(failed.count()).isEqualTo(failedBefore + 1);
    // 잠금 대기 상한(300ms)까지 기다린 뒤 실패했다
    assertThat(failed.totalTime(TimeUnit.MILLISECONDS) - failedWaitBefore)
        .isGreaterThanOrEqualTo(300);
    assertThat(acquired.count()).isEqualTo(acquiredBefore + 1);
  }

  private ResultActions addPart(String key) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/parts", room)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"zone\":\"방\",\"name\":\"다락\"}"));
  }

  private long actions() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ?", Long.class, room);
  }

  private int parts() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.room_part WHERE room_record_id = ?", Integer.class, room);
  }
}
