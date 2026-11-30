package com.chilsuitjo.back.notification;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 문자를 켰는데 번호가 수신 거부 목록에 있는 받는 회원(#492 A 계약). 지금 room의 {@code CounterpartReader}는 {@code optedOut}을
 * 늘 거짓으로 주므로(NOTI-8 전) 이 테스트 호실에서만 그 칸을 참으로 바꿔 분기를 본다. 운영 코드는 그대로다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FirstNoticeOptOutTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @MockitoSpyBean private CounterpartReader counterparts;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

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
    tenant = member(true);
    landlord = member(true);
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
    part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        part,
        room);
    UUID thisRoom = room;
    doAnswer(
            invocation -> {
              RoomParties real = (RoomParties) invocation.callRealMethod();
              if (!thisRoom.equals(invocation.getArgument(0))) {
                return real;
              }
              PartyFacts c = real.counterpart();
              return new RoomParties(
                  real.phase(),
                  real.mine(),
                  new PartyFacts(
                      c.partyId(),
                      c.memberId(),
                      c.presence(),
                      c.sharingStoppedAt(),
                      c.smsEnabled(),
                      true,
                      c.maskedName()));
            })
        .when(counterparts)
        .read(any(), any());
  }

  @Test
  void 문자를_켰지만_번호가_수신_거부면_문자_없이_알림만_가고_읽을_때부터_기다린다() throws Exception {
    UUID caseId = idOf(register("opt-1").andReturn().getResponse().getContentAsString());

    assertThat(notices("SMS")).isEmpty();
    assertThat(notices("IN_APP"))
        .singleElement()
        .satisfies(row -> assertThat(row).containsEntry("status", "REQUESTED"));
    assertThat(request(caseId)).containsEntry("first_notified_at", null);

    UUID notification =
        jdbc.queryForObject(
            "SELECT id FROM state.in_app_notification WHERE member_id = ?", UUID.class, landlord);
    mvc.perform(post("/api/me/notifications/{id}/read", notification).with(loginAs(landlord)))
        .andExpect(status().isNoContent());

    Object readAt =
        jdbc.queryForObject(
            "SELECT read_at FROM state.in_app_notification WHERE id = ?",
            Object.class,
            notification);
    assertThat(notices("IN_APP").getFirst())
        .containsEntry("status", "VIEWED")
        .containsEntry("delivered_at", null);
    assertThat(request(caseId))
        .containsEntry("status", "WAITING")
        .containsEntry("first_notified_at", readAt);
  }

  @Test
  void 문자를_끈_회원은_수신_거부여도_알림을_만든_시각부터_기다린다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);

    UUID caseId = idOf(register("opt-2").andReturn().getResponse().getContentAsString());

    assertThat(notices("SMS")).isEmpty();
    assertThat(request(caseId).get("first_notified_at"))
        .isEqualTo(notices("IN_APP").getFirst().get("created_at"));
  }

  private ResultActions register(String key) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/repair-cases", room)
            .with(loginAs(tenant))
            .header("Idempotency-Key", key + "-" + room)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"roomPartId\":\""
                    + part
                    + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                    + "\"uploadTickets\":[\""
                    + UUID.randomUUID()
                    + "\"]}"));
  }

  private static UUID idOf(String body) {
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private Map<String, Object> request(UUID caseId) {
    return jdbc.queryForMap(
        "SELECT status, first_notified_at FROM state.response_request"
            + " WHERE repair_case_id = ? AND kind = 'DEFECT_CONFIRM'",
        caseId);
  }

  private List<Map<String, Object>> notices(String channel) {
    return jdbc.queryForList(
        "SELECT status, delivered_at, created_at FROM state.notice"
            + " WHERE room_record_id = ? AND channel = ? ORDER BY created_at",
        room,
        channel);
  }

  private UUID member(boolean smsEnabled) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', ?, CURRENT_TIMESTAMP, 0)",
        id,
        smsEnabled);
    return id;
  }

  private void seat(PartySide side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side.name(),
        memberId);
  }
}
