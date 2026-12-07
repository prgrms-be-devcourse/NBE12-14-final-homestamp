package com.chilsuitjo.back.notification.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * NOTI-4 보낸 쪽 통지 상태({@code GET /api/rooms/{id}/sent-requests}, 06 4-9, #536)를 실제 API·DB로 본다. 요청·통지는
 * 바로 넣는다(상태를 만드는 길은 작업자·전달 결과 조회 테스트가 본다).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SentRequestApiTest {

  private static final Instant T = Instant.parse("2026-11-30T01:00:00Z");

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID landlordParty;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at,"
            + " version) VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', now(), 0)",
        room);
    tenant = member();
    landlord = member();
    seat("TENANT", tenant);
    landlordParty = seat("LANDLORD", landlord);
  }

  @Test
  void 보낸_쪽은_한_줄과_이력을_보고_받기_전에는_남은_시간이_없다() throws Exception {
    UUID request = request("TENANT");
    UUID later = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,"
            + " kind, channel, status, scheduled_for, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'REQUEST', 'SMS', 'REQUESTED', ?, ?, 0)",
        later,
        room,
        request,
        landlordParty,
        Timestamp.from(Instant.now().plusSeconds(24 * 3600)),
        Timestamp.from(T));

    list(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$", hasSize(1)))
        .andExpect(jsonPath("$[0].requestId").value(request.toString()))
        .andExpect(jsonPath("$[0].kind").value("END_REQUEST"))
        .andExpect(jsonPath("$[0].status").value("WAITING"))
        .andExpect(jsonPath("$[0].line").value("LATER"))
        .andExpect(jsonPath("$[0].renotified").value(false))
        .andExpect(jsonPath("$[0].remainingUntil").value(nullValue()))
        .andExpect(jsonPath("$[0].remainingEstimated").value(false))
        .andExpect(jsonPath("$[0].history", hasSize(1)))
        .andExpect(jsonPath("$[0].history[0].status").value("REQUESTED"))
        .andExpect(jsonPath("$[0].history[0].sentAt").value(nullValue()))
        .andExpect(result -> {
          String body = result.getResponse().getContentAsString();
          // 번호·자리·예정 시각·업체 칸·통지 ID는 내보내지 않는다
          assertThat(body)
              .doesNotContain(
                  "recipient", "scheduled", "provider", "phone", "noticeId", "deferred");
        });
  }

  @Test
  void 기다림이_시작되면_남은_시간의_기한이_보이고_미확인_기한이_있으면_그것이다() throws Exception {
    UUID request = request("TENANT");
    // 조회가 서버 시계와 비교하므로(지난 추정은 주지 않음) 지금 기준으로 잡는다
    Instant delivered =
        Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).minusSeconds(3600);
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = ?, renotify_due_at = ? WHERE id = ?",
        Timestamp.from(delivered),
        Timestamp.from(delivered.plusSeconds(48 * 3600)),
        request);
    notice(request, "REQUEST", "DELIVERED");

    list(tenant)
        .andExpect(jsonPath("$[0].line").value("DELIVERED"))
        .andExpect(
            jsonPath("$[0].remainingUntil").value(delivered.plusSeconds(72 * 3600).toString()))
        .andExpect(jsonPath("$[0].remainingEstimated").value(true));

    jdbc.update(
        "UPDATE state.response_request SET unconfirmed_due_at = ? WHERE id = ?",
        Timestamp.from(delivered.plusSeconds(80 * 3600)),
        request);
    list(tenant)
        .andExpect(
            jsonPath("$[0].remainingUntil").value(delivered.plusSeconds(80 * 3600).toString()))
        .andExpect(jsonPath("$[0].remainingEstimated").value(false));

    // 기다림이 끝난 요청(답함)에는 남은 시간이 없다
    jdbc.update("UPDATE state.response_request SET status = 'ANSWERED' WHERE id = ?", request);
    list(tenant).andExpect(jsonPath("$[0].remainingUntil").value(nullValue()));
  }

  @Test
  void 추정_기한이_지났으면_남은_시간을_주지_않고_요청은_기다림_그대로다() throws Exception {
    UUID request = request("TENANT");
    Instant delivered = Instant.now().minusSeconds(80 * 3600);
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = ?, renotify_due_at = ? WHERE id = ?",
        Timestamp.from(delivered),
        Timestamp.from(delivered.plusSeconds(48 * 3600)),
        request);
    notice(request, "REQUEST", "DELIVERED");

    // 재통지가 밤에 미뤄지거나 실패해 미확인 기한이 없다: 지난 추정 기한을 보이면 미확인처럼 보인다
    list(tenant)
        .andExpect(jsonPath("$[0].status").value("WAITING"))
        .andExpect(jsonPath("$[0].remainingUntil").value(nullValue()))
        .andExpect(jsonPath("$[0].remainingEstimated").value(false));
  }

  @Test
  void 최종_실패한_통지의_이력에는_받는_사람_탓이_아닌_원인만_있고_원인을_모르면_null이다() throws Exception {
    UUID request = request("TENANT");
    // 처음 통지: 원인 없음(받는 사람 쪽 실패이거나 전달 결과를 기한까지 모름), 다음: 우리 쪽 의심, 마지막: 우리 쪽 확인
    failedNotice(request, 0, null);
    failedNotice(request, 1, "OPERATIONAL_SUSPECTED");
    failedNotice(request, 2, "OPERATIONAL");

    list(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].line").value("FAILED"))
        .andExpect(jsonPath("$[0].history", hasSize(3)))
        .andExpect(jsonPath("$[0].history[0].status").value("FAILED"))
        .andExpect(jsonPath("$[0].history[0].failureCause").value(nullValue()))
        .andExpect(jsonPath("$[0].history[1].failureCause").value("OPERATIONAL_SUSPECTED"))
        .andExpect(jsonPath("$[0].history[2].failureCause").value("OPERATIONAL"));
  }

  @Test
  void 실패가_아닌_통지의_원인_칸은_null로_나가고_기존_칸은_그대로다() throws Exception {
    UUID request = request("TENANT");
    notice(request, "REQUEST", "DELIVERED");

    list(tenant)
        .andExpect(jsonPath("$[0].history[0].status").value("DELIVERED"))
        .andExpect(jsonPath("$[0].history[0].failureCause").value(nullValue()))
        .andExpect(jsonPath("$[0].history[0].failedAt").value(nullValue()))
        .andExpect(jsonPath("$[0].history[0].deliveredAt").value(T.toString()))
        .andExpect(result -> {
          String body = result.getResponse().getContentAsString();
          // 원인 칸이 이력 한 칸의 키로 함께 나간다(화면은 없으면 null로 읽는다)
          assertThat(body).contains("\"failureCause\":null");
        });
  }

  @Test
  void 받는_쪽에는_보이지_않고_당사자가_아니면_NOT_FOUND다() throws Exception {
    notice(request("TENANT"), "REQUEST", "SENT");

    list(landlord).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    list(member()).andExpect(status().isNotFound());
  }

  @Test
  void 공유_중단_제한이_살아_있으면_어느_쪽이_그만뒀든_빈_목록이다() throws Exception {
    notice(request("TENANT"), "REQUEST", "VIEWED");
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = now() WHERE id = ?",
        landlordParty);

    list(tenant).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    list(landlord).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mvc.perform(get("/api/rooms/{id}/sent-requests", room)).andExpect(status().isUnauthorized());
  }

  private ResultActions list(UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}/sent-requests", room).with(loginAs(memberId)));
  }

  private UUID request(String side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.response_request (id, room_record_id, kind, requested_by_side, status,"
            + " created_at, version) VALUES (?, ?, 'END_REQUEST', ?, 'WAITING', ?, 0)",
        id,
        room,
        side,
        Timestamp.from(T));
    return id;
  }

  private void notice(UUID request, String kind, String status) {
    boolean sent = !status.equals("REQUESTED");
    jdbc.update(
        "INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,"
            + " kind, channel, status, sent_at, delivered_at, created_at, version)"
            + " VALUES (?, ?, ?, ?, ?, 'SMS', ?, ?, ?, ?, 0)",
        UUID.randomUUID(),
        room,
        request,
        landlordParty,
        kind,
        status,
        sent ? Timestamp.from(T) : null,
        status.equals("DELIVERED") || status.equals("VIEWED") ? Timestamp.from(T) : null,
        Timestamp.from(T));
  }

  private void failedNotice(UUID request, int order, String cause) {
    jdbc.update(
        "INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,"
            + " kind, channel, status, sent_at, failed_at, failure_cause, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'REQUEST', 'SMS', 'FAILED', ?, ?, ?, ?, 0)",
        UUID.randomUUID(),
        room,
        request,
        landlordParty,
        Timestamp.from(T.plusSeconds(order * 60L)),
        Timestamp.from(T.plusSeconds(order * 60L + 30)),
        cause,
        Timestamp.from(T.plusSeconds(order * 60L)));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID seat(String side, UUID memberId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at,"
            + " created_at, version) VALUES (?, ?, ?, ?, 'CONNECTED', now(), now(), 0)",
        id,
        room,
        side,
        memberId);
    return id;
  }
}
