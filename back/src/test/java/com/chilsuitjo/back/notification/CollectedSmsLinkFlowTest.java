package com.chilsuitjo.back.notification;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.jayway.jsonpath.JsonPath;
import java.sql.Timestamp;
import java.util.List;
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
import org.springframework.test.web.servlet.ResultActions;

/**
 * 모은 문자 링크 흐름을 실제 행동 API·작업자·가짜 발송기로 끝까지 본다(#678, NOTI-1). 세입자가 수리 건을 등록하고 종료를 요청하면 집주인에게 요청 문자 두
 * 통이 쌓이고, 작업자가 한 통으로 모아 보낸다. 집주인이 그 문자의 {@code /r/}를 열면 {@code batch}로 두 요청을 받고, 목록을 그린 뒤 {@code
 * shown}으로 나머지 통지가 열람이 되며, 답은 요청마다 따로다. 이끈 요청이 닫히거나 공유를 그만두면 {@code batch}가 줄어든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.outbox.worker.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CollectedSmsLinkFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private OutboxWorker worker;
  @Autowired private FakeSmsGateway gateway;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;
  private UUID caseId;

  @BeforeEach
  void setUp() throws Exception {
    gateway.reset();
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '모은 문자 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    tenant = member();
    landlord = member();
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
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
  }

  @Test
  void 모은_문자를_열고_목록을_그린_뒤_shown하면_모두_열람이고_답은_요청마다_따로다() throws Exception {
    UUID lead = sendCollected();
    List<UUID> sms = landlordSms();
    UUID other = sms.stream().filter(id -> !id.equals(lead)).findFirst().orElseThrow();
    UUID leadRequest = requestOf(lead);
    UUID otherRequest = requestOf(other);

    // 다른 사람이 열거나 그 문자로 shown하면 있는지 드러내지 않고 아무것도 바꾸지 않는다
    open(lead, tenant).andExpect(status().isNotFound());
    shown(tenant, lead, leadRequest, otherRequest).andExpect(status().isNotFound());
    assertThat(noticeStatus(lead)).isEqualTo("SENT");

    // /r/ 열기: 연 통지만 열람, 목록은 두 요청
    String body =
        open(lead, landlord)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.batch.length()").value(2))
            .andExpect(
                jsonPath("$.batch[*].kind")
                    .value(
                        org.hamcrest.Matchers.containsInAnyOrder(
                            "DEFECT_CONFIRM", "CLOSE_CONFIRM")))
            .andReturn()
            .getResponse()
            .getContentAsString();
    List<String> ids = JsonPath.read(body, "$.batch[*].requestId");
    assertThat(ids).containsExactlyInAnyOrder(leadRequest.toString(), otherRequest.toString());
    assertThat(noticeStatus(lead)).isEqualTo("VIEWED");
    assertThat(noticeStatus(other)).isEqualTo("SENT");
    assertThat(firstNotifiedAt(otherRequest)).isNull();

    // 목록을 그린 뒤 shown: 나머지 문자도 열람, 다시 불러도 그대로
    shown(landlord, lead, leadRequest, otherRequest).andExpect(status().isOk());
    assertThat(noticeStatus(other)).isEqualTo("VIEWED");
    Timestamp started = firstNotifiedAt(otherRequest);
    assertThat(started).isNotNull();
    shown(landlord, lead, leadRequest, otherRequest)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.viewed").value(0));
    assertThat(firstNotifiedAt(otherRequest)).isEqualTo(started);

    // 답은 요청마다: 하자 확인에 답해도 종료 확인은 그대로 기다린다
    UUID defect = requestOfKind("DEFECT_CONFIRM");
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "ack-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    assertThat(requestStatus(defect)).isEqualTo("ANSWERED");
    assertThat(requestStatus(requestOfKind("CLOSE_CONFIRM"))).isEqualTo("WAITING");

    // 닫힌 요청은 목록에서 빠져 남은 한 건만
    open(lead, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.batch.length()").value(1))
        .andExpect(
            jsonPath("$.batch[0].requestId").value(requestOfKind("CLOSE_CONFIRM").toString()));
  }

  @Test
  void 공유를_그만두면_목록이_비고_shown은_아무것도_적지_않는다() throws Exception {
    UUID lead = sendCollected();
    UUID other = landlordSms().stream().filter(id -> !id.equals(lead)).findFirst().orElseThrow();
    UUID otherRequest = requestOf(other);

    // 공유 그만두기(#698 CONS-3)가 남기는 상태: 그만둔 자리, 그 호실의 열린 요청은 SHARING_STOPPED로 닫힘(waits.closeAll).
    // 그만두기 API(#698)가 dev에 들어오면 SQL 대신 그 API로 바꾼다
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = now()"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    jdbc.update(
        "UPDATE state.response_request SET status = 'CLOSED', closed_reason = 'SHARING_STOPPED',"
            + " closed_at = now() WHERE room_record_id = ? AND status = 'WAITING'",
        room);

    open(lead, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.batch.length()").value(0));
    shown(landlord, lead, requestOf(lead), otherRequest)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.viewed").value(0));
    assertThat(noticeStatus(other)).isEqualTo("SENT");
  }

  /** 등록(하자 확인)과 종료 요청(종료 확인)으로 집주인에게 문자 두 통을 쌓고, 모으기 시각을 지나 작업자가 한 통으로 보낸다. 이끈 통지를 돌려준다. */
  private UUID sendCollected() throws Exception {
    register();
    act("start");
    act("request-close");
    List<UUID> queued = landlordSms();
    assertThat(queued).hasSize(2);
    jdbc.update(
        "UPDATE state.outbox SET next_attempt_at = ? WHERE dedupe_key IN (?, ?)",
        Timestamp.from(java.time.Instant.now().minusSeconds(1)),
        "sms:" + queued.get(0),
        "sms:" + queued.get(1));
    for (int i = 0; i < 5 && gateway.sentBatchIds().isEmpty(); i++) {
      worker.runOnce();
    }
    // 실제 문자는 한 통이고 두 통지가 같은 묶음 ID다
    assertThat(gateway.sentBatchIds()).hasSize(1);
    UUID lead = gateway.sentBatchIds().getFirst();
    for (UUID id : queued) {
      assertThat(noticeStatus(id)).isEqualTo("SENT");
      assertThat(
              jdbc.queryForObject(
                  "SELECT batch_lead_id FROM state.notice WHERE id = ?", UUID.class, id))
          .isEqualTo(lead);
    }
    return lead;
  }

  private ResultActions open(UUID notice, UUID who) throws Exception {
    return mvc.perform(post("/api/me/notices/{id}/open", notice).with(loginAs(who)));
  }

  private ResultActions shown(UUID who, UUID opened, UUID... requestIds) throws Exception {
    StringBuilder ids = new StringBuilder();
    for (UUID id : requestIds) {
      ids.append(ids.isEmpty() ? "" : ",").append('"').append(id).append('"');
    }
    return mvc.perform(
        post("/api/rooms/{id}/requests/shown", room)
            .with(loginAs(who))
            .header("Idempotency-Key", "shown-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"requestIds\":[" + ids + "],\"openedNoticeId\":\"" + opened + "\"}"));
  }

  private List<UUID> landlordSms() {
    return jdbc.queryForList(
        """
        SELECT n.id FROM state.notice n JOIN state.party p ON p.id = n.recipient_party_id
        WHERE n.room_record_id = ? AND n.channel = 'SMS' AND p.side = 'LANDLORD'
        ORDER BY n.created_at, n.id
        """,
        UUID.class,
        room);
  }

  private UUID requestOf(UUID notice) {
    return jdbc.queryForObject(
        "SELECT response_request_id FROM state.notice WHERE id = ?", UUID.class, notice);
  }

  private UUID requestOfKind(String kind) {
    return jdbc.queryForObject(
        "SELECT id FROM state.response_request WHERE room_record_id = ? AND kind = ?",
        UUID.class,
        room,
        kind);
  }

  private String requestStatus(UUID request) {
    return jdbc.queryForObject(
        "SELECT status FROM state.response_request WHERE id = ?", String.class, request);
  }

  private Timestamp firstNotifiedAt(UUID request) {
    return jdbc.queryForObject(
        "SELECT first_notified_at FROM state.response_request WHERE id = ?",
        Timestamp.class,
        request);
  }

  private String noticeStatus(UUID notice) {
    return jdbc.queryForObject(
        "SELECT status FROM state.notice WHERE id = ?", String.class, notice);
  }

  private void act(String action) throws Exception {
    mvc.perform(
            post("/api/repair-cases/{id}/" + action, caseId)
                .with(loginAs(tenant))
                .header("Idempotency-Key", action + "-" + UUID.randomUUID()))
        .andExpect(status().isOk());
  }

  private void register() throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
                            + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                            + "\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    caseId = UUID.fromString(JsonPath.read(body, "$.id"));
  }

  /** 인증된 번호가 있고 문자를 켠 회원. */
  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, phone, phone_verified_at, created_at, version)"
            + " VALUES (?, 'ACTIVE', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
        id,
        "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000)));
    return id;
  }

  private void connected(PartySide side, UUID memberId) {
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
