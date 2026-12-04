package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 입구 스위치가 꺼진 판({@code app.sharing.entry.enabled=false}, 기본값·prod, #314 D 7333479951). 새 그만두기는 버튼도
 * API도 없고({@code NOT_FOUND}), 지금 공유 중단인 자리는 미리보기·다시 공유가 열려 있다. 그만둔 자리가 아니면 다시 공유 쪽도 {@code
 * NOT_FOUND}다. 버튼과 API가 같은 판단인지 자리 상태마다 본다. 켜진 판은 {@code SharingApiTest}(test 프로필 기본값)가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.sharing.entry.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SharingEntryOffApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private UUID room;
  private UUID tenant;
  private UUID landlord;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    tenant = member();
    landlord = member();
  }

  @Test
  void 꺼져_있으면_연결된_사람에게_그만두기_버튼이_없고_API는_없는_것처럼_NOT_FOUND다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");

    detail(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.availableActions", not(hasItem("stop-sharing"))))
        .andExpect(jsonPath("$.availableActions", not(hasItem("resume-sharing"))));
    stop(tenant)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(ErrorCode.NOT_FOUND.name()));
    // 그만둔 자리가 아니면 다시 공유 쪽도 없는 것처럼
    preview(tenant).andExpect(status().isNotFound());
    resume(tenant, 0).andExpect(status().isNotFound());
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ?"
                    + " AND type IN ('STOP_SHARING', 'RESUME_SHARING', 'SHARE_CONSENT')",
                Integer.class,
                room))
        .isZero();
  }

  @Test
  void 꺼져_있어도_이미_그만둔_자리는_미리보기와_다시_공유가_열려_있다() throws Exception {
    seat("TENANT", tenant, "SHARING_STOPPED");
    seat("LANDLORD", landlord, "CONNECTED");

    detail(tenant)
        .andExpect(jsonPath("$.availableActions", hasItem("resume-sharing")))
        .andExpect(jsonPath("$.availableActions", not(hasItem("stop-sharing"))));
    // 남은 사람은 새로 그만둘 수 없다
    detail(landlord).andExpect(jsonPath("$.availableActions", not(hasItem("stop-sharing"))));
    stop(landlord).andExpect(status().isNotFound());

    preview(tenant).andExpect(status().isOk()).andExpect(jsonPath("$.recordCount").value(0));
    resume(tenant, 0)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.myStatus").value("CONNECTED"));

    // 다시 공유한 뒤에는 꺼진 판이라 다시 그만둘 길이 없다
    detail(tenant)
        .andExpect(jsonPath("$.availableActions", not(hasItem("stop-sharing"))))
        .andExpect(jsonPath("$.availableActions", not(hasItem("resume-sharing"))));
  }

  private ResultActions detail(UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}", room).with(loginAs(memberId)));
  }

  private ResultActions stop(UUID memberId) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/stop-sharing", room)
            .with(loginAs(memberId))
            .header("Idempotency-Key", UUID.randomUUID().toString()));
  }

  private ResultActions preview(UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}/resume-sharing/preview", room).with(loginAs(memberId)));
  }

  private ResultActions resume(UUID memberId, int seen) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/resume-sharing", room)
            .with(loginAs(memberId))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"consentVersion\":\"" + shareConsent + "\",\"seenRecordCount\":" + seen + "}"));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void seat(String side, UUID memberId, String status) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, sharing_stopped_at,
           created_at, version)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP,
          CASE WHEN CAST(? AS varchar) = 'SHARING_STOPPED' THEN CURRENT_TIMESTAMP END,
          CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId,
        status,
        status);
  }
}
