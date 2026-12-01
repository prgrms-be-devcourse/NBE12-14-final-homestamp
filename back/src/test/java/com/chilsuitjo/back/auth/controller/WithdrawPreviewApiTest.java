package com.chilsuitjo.back.auth.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 06 4-1 {@code GET /api/me/withdraw-preview}(KEEP-4e, #461). 보안 설정까지 띄워 토큰으로 부른다. 행은 DB에 바로 넣고
 * 테스트가 끝나면 되돌린다. 호실을 나누는 경우는 {@code JpaRoomWithdrawalImpactTest}가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class WithdrawPreviewApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Test
  void KEEP_4e_함께_쓴_호실과_상대_혼자_쓴_호실을_센다() throws Exception {
    UUID me = member("ACTIVE");
    room(me, member("ACTIVE"), "CONNECTED", true);
    room(me, member("ACTIVE"), "CONNECTED", true);
    room(me, null, "INVITED", false);
    room(me, member("WITHDRAWN"), "WITHDRAWN", true);

    mvc.perform(get("/api/me/withdraw-preview").with(loginAs(me)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.sharedRooms").value(2))
        .andExpect(jsonPath("$.counterparts").value(2))
        .andExpect(jsonPath("$.soloRooms").value(1))
        .andExpect(jsonPath("$.deletedOnBothWithdrawn").value(1));
  }

  @Test
  void 호실이_없으면_모두_0() throws Exception {
    mvc.perform(get("/api/me/withdraw-preview").with(loginAs(member("ACTIVE"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.sharedRooms").value(0))
        .andExpect(jsonPath("$.counterparts").value(0))
        .andExpect(jsonPath("$.soloRooms").value(0))
        .andExpect(jsonPath("$.deletedOnBothWithdrawn").value(0))
        .andExpect(jsonPath("$.unseenRecords").value(0))
        .andExpect(jsonPath("$.revealedRecords").value(0));
  }

  @Test
  void 탈퇴한_회원과_없는_회원의_남은_토큰은_LOGIN_REQUIRED() throws Exception {
    for (UUID memberId : new UUID[] {member("WITHDRAWN"), UUID.randomUUID()}) {
      mvc.perform(get("/api/me/withdraw-preview").with(loginAs(memberId)))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value(ErrorCode.LOGIN_REQUIRED.name()));
    }
  }

  @Test
  void 토큰이_없으면_LOGIN_REQUIRED() throws Exception {
    mvc.perform(get("/api/me/withdraw-preview"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(ErrorCode.LOGIN_REQUIRED.name()));
  }

  private UUID member(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, sms_enabled, status, withdrawn_at, created_at, version)"
            + " VALUES (?, true, ?, ?, CURRENT_TIMESTAMP, 0)",
        id,
        status,
        status.equals("WITHDRAWN") ? Timestamp.from(Instant.now()) : null);
    return id;
  }

  /** 내가 집주인으로 만든 호실. 세입자 자리는 {@code tenantStatus}이고, 연결된 적 있으면 처음 연결 시각을 채운다. */
  private void room(UUID landlord, UUID tenant, String tenantStatus, boolean connectedOnce) {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    UUID room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, counterpart_first_connected_at,
           created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'LANDLORD', ?, CURRENT_TIMESTAMP, 0)
        """,
        room,
        connectedOnce ? Timestamp.from(Instant.now()) : null);
    seat(room, "LANDLORD", landlord, "CONNECTED");
    seat(room, "TENANT", tenant, tenantStatus);
  }

  private void seat(UUID room, String side, UUID memberId, String status) {
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, member_id, status, created_at, version)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId,
        status);
  }
}
