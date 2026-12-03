package com.chilsuitjo.back.repair.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상대 없이 남긴 수리 건은 상대를 초대할 때 확인 요청이 열린다(#562, #370 SV-05, 03 1-1 "상대가 나중에 오면"). 초대 API부터 {@code
 * InviteRequestLinker}·실제 {@code JpaRepairsAwaitingConfirm}·DB {@code WaitService}까지 띄워 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairInviteRequestApiTest {

  /**
   * 다른 초대 테스트({@code RoomInviteApiTest} 등)와 같은 법정동. 앞 두 자리가 같으면 시·도 이름도 같아야 한다({@code
   * RegionApiTest}).
   */
  private static final String REGION = "9799999901";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;

  private UUID me;
  private UUID room;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '초대동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    me = member();
    room = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at,"
            + " version) VALUES (?, ?, '302호', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)",
        room,
        REGION);
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at,"
            + " created_at, version) VALUES (?, ?, 'TENANT', ?, 'CONNECTED', CURRENT_TIMESTAMP,"
            + " CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        me);
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, status, created_at, version)"
            + " VALUES (?, ?, 'LANDLORD', 'EMPTY', CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room);
    part = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order, created_at,"
            + " version) VALUES (?, ?, '욕실', '천장', 0, CURRENT_TIMESTAMP, 0)",
        part,
        room);
  }

  @Test
  void 초대하면_끝나지_않은_건은_하자_확인을_혼자_끝낸_건은_종료_확인을_연다() throws Exception {
    UUID open = repair("IN_PROGRESS", "PENDING", null);
    UUID closedAlone = repair("DONE", "PENDING", "TENANT");

    invite().andExpect(status().isOk());

    assertThat(requests())
        .containsExactlyInAnyOrder(
            List.of(open, "DEFECT_CONFIRM", "TENANT", "WAITING"),
            List.of(closedAlone, "CLOSE_CONFIRM", "TENANT", "WAITING"));
  }

  @Test
  void 하자_인정에_답했거나_양측이_끝낸_건은_열지_않는다() throws Exception {
    repair("NOT_STARTED", "ACK", null);
    repair("DONE", "ACK", "BOTH");

    invite().andExpect(status().isOk());

    assertThat(requests()).isEmpty();
  }

  /** 요청마다 (수리 건, 종류, 요청한 측, 상태). */
  private List<List<Object>> requests() {
    return jdbc
        .queryForList(
            "SELECT repair_case_id, kind, requested_by_side, status FROM state.response_request"
                + " WHERE room_record_id = ? AND repair_case_id IS NOT NULL",
            room)
        .stream()
        .map((Map<String, Object> r) ->
            List.of(
                r.get("repair_case_id"),
                r.get("kind"),
                r.get("requested_by_side"),
                r.get("status")))
        .toList();
  }

  private org.springframework.test.web.servlet.ResultActions invite() throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/invite", room)
            .with(loginAs(me))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"phone\":\""
                    + newPhone()
                    + "\",\"consentVersion\":\""
                    + CURRENT
                    + "\",\"record\":null}"));
  }

  /** 세입자가 상대 없이 남긴 수리 건. 지금 판 FK는 지연 검사라 수리 건과 판을 한 트랜잭션에 넣는다. */
  private UUID repair(String status, String defectAck, String closedBy) {
    UUID id = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    transaction.executeWithoutResult(tx -> {
      jdbc.update(
          "INSERT INTO state.repair_case (id, room_record_id, current_content_id, status,"
              + " closed_by, defect_ack, money_status, created_by_side, created_at, version)"
              + " VALUES (?, ?, ?, ?, ?, ?, 'UNDECIDED', 'TENANT', CURRENT_TIMESTAMP, 0)",
          id,
          room,
          content,
          status,
          closedBy,
          defectAck);
      jdbc.update(
          "INSERT INTO record.repair_content (id, room_record_id, repair_case_id, no,"
              + " room_part_id, title, created_by_side, created_at)"
              + " VALUES (?, ?, ?, 1, ?, '누수', 'TENANT', CURRENT_TIMESTAMP)",
          content,
          room,
          id,
          part);
    });
    return id;
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, display_name, phone, phone_verified_at, status, created_at,"
            + " version) VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id,
        newPhone());
    return id;
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
