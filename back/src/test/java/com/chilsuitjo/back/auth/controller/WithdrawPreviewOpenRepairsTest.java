package com.chilsuitjo.back.auth.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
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
 * 탈퇴 전 안내의 진행 중인 수리 건 수({@code openRepairs}, 06 KEEP-4e, #461). 수리 건은 실제 API로 등록하고, 호실 단계(정산 완료·상대
 * 탈퇴·공유 중단)는 등록한 뒤 DB에서 바꾼다. 보이는 범위·상태를 세는 규칙은 repair {@code RepairOpenCountsTest}가 보고, 여기서는 room이
 * 고른 호실만 넘겨 더하는지를 본다.
 *
 * <p>수리 건 등록이 따로 트랜잭션을 열어 커밋하므로 이 클래스는 테스트 트랜잭션으로 감싸지 않는다(호실·회원은 테스트마다 새로 만든다).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WithdrawPreviewOpenRepairsTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private UUID me;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    me = member();
  }

  @Test
  void KEEP_4e_공동_기록_호실들의_처리_완료가_아닌_수리_건을_더한다() throws Exception {
    UUID first = sharedRoom(member());
    UUID firstPart = part(first);
    register(first, firstPart, me, "천장 누수");
    UUID done = register(first, firstPart, me, "보일러 고장");
    act(done, me, "start");
    act(done, me, "request-close");
    UUID landlord = counterpartOf(first);
    act(done, landlord, "confirm-close");
    UUID waiting = register(first, firstPart, me, "창문 깨짐");
    act(waiting, me, "start");
    act(waiting, me, "request-close");
    UUID second = sharedRoom(member());
    register(second, part(second), me, "문 고장");

    // 첫 호실: 시작 전 1 + 종료 확인 대기 1(처리 완료는 뺌), 둘째 호실: 1
    preview()
        .andExpect(jsonPath("$.sharedRooms").value(2))
        .andExpect(jsonPath("$.openRepairs").value(3));
  }

  @Test
  void 정산_완료_호실의_수리_건은_세지_않는다() throws Exception {
    UUID settled = sharedRoom(member());
    register(settled, part(settled), me, "천장 누수");
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        settled);

    preview()
        .andExpect(jsonPath("$.sharedRooms").value(1))
        .andExpect(jsonPath("$.openRepairs").value(0));
  }

  @Test
  void 상대가_이미_탈퇴한_호실과_혼자_쓴_호실의_수리_건은_세지_않는다() throws Exception {
    UUID bothWithdrawn = sharedRoom(member());
    register(bothWithdrawn, part(bothWithdrawn), me, "천장 누수");
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        bothWithdrawn);
    UUID solo = room(false);
    seat(solo, "TENANT", me, "CONNECTED");
    seat(solo, "LANDLORD", null, "INVITED");
    register(solo, part(solo), me, "보일러 고장");

    preview()
        .andExpect(jsonPath("$.deletedOnBothWithdrawn").value(1))
        .andExpect(jsonPath("$.soloRooms").value(1))
        .andExpect(jsonPath("$.openRepairs").value(0));
  }

  @Test
  void 공유를_그만둔_뒤_상대가_등록한_수리_건은_세지_않는다() throws Exception {
    UUID room = sharedRoom(member());
    UUID part = part(room);
    register(room, part, me, "천장 누수");
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        room);
    register(room, part, counterpartOf(room), "보일러 고장");

    // 목록과 같게 그만두기 전에 내가 등록한 1건만 보인다
    preview()
        .andExpect(jsonPath("$.sharedRooms").value(1))
        .andExpect(jsonPath("$.openRepairs").value(1));
  }

  @Test
  void 공동_기록_호실이_없으면_0() throws Exception {
    preview().andExpect(jsonPath("$.openRepairs").value(0));
  }

  // ---- 준비물 ----

  private ResultActions preview() throws Exception {
    return mvc.perform(get("/api/me/withdraw-preview").with(loginAs(me)))
        .andExpect(status().isOk());
  }

  /** 내가 세입자이고 집주인이 연결된 적 있는 호실. */
  private UUID sharedRoom(UUID landlord) {
    UUID room = room(true);
    seat(room, "TENANT", me, "CONNECTED");
    seat(room, "LANDLORD", landlord, "CONNECTED");
    return room;
  }

  private UUID counterpartOf(UUID room) {
    return jdbc.queryForObject(
        "SELECT member_id FROM state.party WHERE room_record_id = ? AND side = 'LANDLORD'",
        UUID.class,
        room);
  }

  private UUID register(UUID roomId, UUID partId, UUID who, String title) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", roomId)
                    .with(loginAs(who))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + partId
                            + "\",\"title\":\""
                            + title
                            + "\",\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private void act(UUID caseId, UUID who, String action) throws Exception {
    mvc.perform(
            post("/api/repair-cases/{id}/" + action, caseId)
                .with(loginAs(who))
                .header("Idempotency-Key", action + "-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isOk());
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID room(boolean connectedOnce) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, counterpart_first_connected_at,
           created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        connectedOnce ? Timestamp.from(Instant.now()) : null);
    return id;
  }

  private void seat(UUID room, String side, UUID memberId, String seatStatus) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId,
        seatStatus,
        memberId == null ? null : Timestamp.from(Instant.now()));
  }

  /** 기본 목록(V7)에서 복사된 "방 › 천장". */
  private UUID part(UUID roomId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        id,
        roomId);
    return id;
  }
}
