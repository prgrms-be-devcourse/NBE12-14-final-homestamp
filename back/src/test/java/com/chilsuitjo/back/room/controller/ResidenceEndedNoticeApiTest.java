package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.controller.RoomEndDetailApiTest.key;
import static com.chilsuitjo.back.room.controller.RoomEndDetailApiTest.member;
import static com.chilsuitjo.back.room.controller.RoomEndDetailApiTest.moveOut;
import static com.chilsuitjo.back.room.controller.RoomEndDetailApiTest.region;
import static com.chilsuitjo.back.room.controller.RoomEndDetailApiTest.room;
import static com.chilsuitjo.back.room.controller.RoomEndDetailApiTest.seat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.service.RoomEndNotices;
import com.jayway.jsonpath.JsonPath;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 거주 종료 안내(03 A 204, 08 부록, #821). 거주 종료가 되는 트랜잭션에서 연결된 양쪽 회원에게 한 번 남기고, 알림 목록({@code GET
 * /api/me/notifications})이 자동 마감 예정일과 내가 요청했다가 그 거주 종료로 닫힌 확인 요청 수를 채운다. 미확인 뒤 적용은 {@code
 * RoomEndUnconfirmedWorkerTest}, 퇴거 점검 마침은 {@code InspectionFinishApiTest}가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.room.end.actions-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResidenceEndedNoticeApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private RoomEndNotices notices;

  private UUID tenant;
  private UUID landlord;

  @BeforeEach
  void setUp() {
    region(jdbc);
    tenant = member(jdbc);
    landlord = member(jdbc);
  }

  @Test
  void 세입자가_이사했어요를_누르면_양쪽에_한_번씩_남고_각자_요청했던_닫힌_건수만_센다() throws Exception {
    UUID room = room(jdbc, "LIVING");
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    // 세입자가 연 것: 하자 확인·진행 상황 묻기는 셈, 종료 확인(기다림)은 거주 종료로 닫혀도 세지 않음
    request(room, "DEFECT_CONFIRM", "TENANT");
    request(room, "PROGRESS_CHECK", "TENANT");
    request(room, "CLOSE_CONFIRM", "TENANT");
    // 집주인이 연 것 하나
    request(room, "DEFECT_CONFIRM", "LANDLORD");

    moveOut(mvc, room, tenant).andExpect(status().isOk());

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT ended_at, autoclose_due_at FROM state.room_record WHERE id = ?", room);
    Instant endedAt = ((Timestamp) row.get("ended_at")).toInstant();
    Instant due = ((Timestamp) row.get("autoclose_due_at")).toInstant();
    Map<String, Object> mine = residenceEnded(tenant);
    // 알림은 거주 종료와 같은 트랜잭션에서 남지만 알림 시계로 찍혀 거주 종료 시각보다 조금 뒤다(같은 요청 안)
    assertThat(Instant.parse((String) mine.get("createdAt")))
        .isAfterOrEqualTo(endedAt)
        .isBefore(endedAt.plusSeconds(5));
    // 문장 날짜는 알림 시각이 아니라 저장된 거주 종료 시각이다(#821)
    assertThat(Instant.parse((String) mine.get("endedAt"))).isEqualTo(endedAt);
    assertThat(Instant.parse((String) mine.get("autocloseDueAt"))).isEqualTo(due);
    assertThat(mine.get("closedRequestCount")).isEqualTo(2);
    assertThat(mine.get("kind")).isEqualTo("SERVICE");
    assertThat(mine.get("target")).isNull();
    assertThat(residenceEnded(landlord).get("closedRequestCount")).isEqualTo(1);
  }

  @Test
  void 거주_종료_요청을_세입자가_확인하면_양쪽에_남고_거주_종료_요청_자체는_세지_않는다() throws Exception {
    UUID room = room(jdbc, "LIVING");
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, room, landlord).andExpect(status().isOk());
    confirm(room, tenant);

    assertThat(residenceEnded(landlord).get("closedRequestCount")).isEqualTo(0);
    assertThat(residenceEnded(tenant).get("closedRequestCount")).isEqualTo(0);
  }

  @Test
  void 거주_종료_요청이_열린_채_세입자가_이사했어요면_거주_종료로_닫힌_그_요청도_세지_않는다() throws Exception {
    UUID room = room(jdbc, "LIVING");
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, room, landlord).andExpect(status().isOk());
    moveOut(mvc, room, tenant).andExpect(status().isOk());

    assertThat(
            jdbc.queryForObject(
                "SELECT closed_reason FROM state.response_request"
                    + " WHERE room_record_id = ? AND kind = 'END_REQUEST'",
                String.class,
                room))
        .isEqualTo("ROOM_ENDED");
    assertThat(residenceEnded(landlord).get("closedRequestCount")).isEqualTo(0);
  }

  @Test
  void 공유를_그만둔_사람도_받고_탈퇴한_자리와_연결_전_자리는_받지_않는다() throws Exception {
    UUID stopped = room(jdbc, "LIVING");
    seat(jdbc, stopped, "TENANT", tenant, "SHARING_STOPPED");
    seat(jdbc, stopped, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, stopped, tenant).andExpect(status().isOk());
    assertThat(recipients(stopped)).containsExactlyInAnyOrder(tenant, landlord);

    UUID withdrawn = room(jdbc, "LIVING");
    seat(jdbc, withdrawn, "TENANT", null, "WITHDRAWN");
    seat(jdbc, withdrawn, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, withdrawn, landlord).andExpect(status().isOk());
    assertThat(recipients(withdrawn)).containsExactly(landlord);

    UUID numberOnly = room(jdbc, "LIVING");
    seat(jdbc, numberOnly, "TENANT", null, "NUMBER_ONLY");
    seat(jdbc, numberOnly, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, numberOnly, landlord).andExpect(status().isOk());
    assertThat(recipients(numberOnly)).containsExactly(landlord);
  }

  @Test
  void 다시_불려도_회원마다_한_줄이고_거주_종료가_되돌려지면_남지_않는다() throws Exception {
    UUID room = room(jdbc, "LIVING");
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, room, tenant).andExpect(status().isOk());

    int again =
        new TransactionTemplate(transactionManager).execute(s -> notices.residenceEnded(room));
    assertThat(again).isZero();
    assertThat(recipients(room)).containsExactlyInAnyOrder(tenant, landlord);

    UUID other = room(jdbc, "LIVING");
    seat(jdbc, other, "TENANT", tenant, "CONNECTED");
    seat(jdbc, other, "LANDLORD", landlord, "CONNECTED");
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(s -> {
          assertThat(notices.residenceEnded(other)).isEqualTo(2);
          s.setRollbackOnly();
        });
    assertThat(recipients(other)).isEmpty();
  }

  @Test
  void 정산_완료_뒤에는_마감_예정일이_없고_닫힌_건수는_그대로다() throws Exception {
    UUID room = room(jdbc, "LIVING");
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    request(room, "DEFECT_CONFIRM", "TENANT");
    moveOut(mvc, room, tenant).andExpect(status().isOk());
    assertThat(residenceEnded(tenant).get("autocloseDueAt")).isNotNull();

    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', settled_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        room);

    Map<String, Object> mine = residenceEnded(tenant);
    assertThat(mine.get("autocloseDueAt")).isNull();
    assertThat(mine.get("closedRequestCount")).isEqualTo(1);
    assertThat(mine.get("endedAt")).isNotNull();
  }

  @Test
  void 다른_알림에는_두_칸이_비어_있다() throws Exception {
    UUID room = room(jdbc, "LIVING");
    seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    seat(jdbc, room, "LANDLORD", landlord, "CONNECTED");
    moveOut(mvc, room, landlord).andExpect(status().isOk());
    confirm(room, tenant);
    jdbc.update(
        """
        INSERT INTO state.in_app_notification (id, member_id, kind, topic, expires_at, created_at, version)
        VALUES (?, ?, 'SERVICE', 'PASSWORD_CHANGED', CURRENT_TIMESTAMP + INTERVAL '30 days',
          CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        tenant);

    List<Map<String, Object>> lines = lines(tenant);
    Map<String, Object> password =
        lines.stream().filter(l -> "PASSWORD_CHANGED".equals(l.get("topic"))).findFirst().get();
    assertThat(password.get("endedAt")).isNull();
    assertThat(password.get("autocloseDueAt")).isNull();
    assertThat(password.get("closedRequestCount")).isNull();
  }

  // ---- 돕는 것 ----

  private void confirm(UUID room, UUID memberId) throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/move-out/confirm", room)
                .with(loginAs(memberId))
                .header("Idempotency-Key", key()))
        .andExpect(status().isOk());
  }

  private List<Map<String, Object>> lines(UUID memberId) throws Exception {
    String body =
        mvc.perform(get("/api/me/notifications").with(loginAs(memberId)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(body, "$");
  }

  private Map<String, Object> residenceEnded(UUID memberId) throws Exception {
    List<Map<String, Object>> found =
        lines(memberId).stream().filter(l -> "RESIDENCE_ENDED".equals(l.get("topic"))).toList();
    assertThat(found).hasSize(1);
    return found.get(0);
  }

  private List<UUID> recipients(UUID room) {
    return jdbc.queryForList(
        "SELECT member_id FROM state.in_app_notification"
            + " WHERE room_record_id = ? AND topic = 'RESIDENCE_ENDED'",
        UUID.class,
        room);
  }

  /** 기다리는 요청 하나(대상 수리 건을 함께 만든다). */
  private void request(UUID room, String kind, String requestedBySide) {
    UUID repair = repair(room);
    jdbc.update(
        """
        INSERT INTO state.response_request (id, room_record_id, kind, repair_case_id,
          requested_by_side, status, created_at, version)
        VALUES (?, ?, ?, ?, ?, 'WAITING', CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        kind,
        repair,
        requestedBySide);
  }

  private UUID repair(UUID room) {
    UUID id = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    UUID part = UUID.randomUUID();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          jdbc.update(
              "INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order,"
                  + " created_at, version) VALUES (?, ?, '방', '천장', 0, CURRENT_TIMESTAMP, 0)",
              part,
              room);
          jdbc.update(
              """
              INSERT INTO state.repair_case (id, room_record_id, current_content_id, status,
                defect_ack, money_status, created_by_side, created_at, version)
              VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT', CURRENT_TIMESTAMP, 0)
              """,
              id,
              room,
              content);
          jdbc.update(
              """
              INSERT INTO record.repair_content (id, room_record_id, repair_case_id, no,
                room_part_id, title, created_by_side, created_at)
              VALUES (?, ?, ?, 1, ?, '누수', 'TENANT', CURRENT_TIMESTAMP)
              """,
              content,
              room,
              id,
              part);
        });
    return id;
  }
}
