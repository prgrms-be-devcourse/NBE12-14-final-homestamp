package com.chilsuitjo.back.notification;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.Replay;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.service.RenotifyWorker;
import com.chilsuitjo.back.notification.service.UnconfirmedWorker;
import com.chilsuitjo.back.repair.rule.RepairTransitions;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 확인 요청의 한 사람 여정을 실제 API·작업자·DB로 끝까지 본다(#492 첫 통지 → SV-25 재통지 → K-11 미확인). 외부 문자는 보내지 않는다: 문자 작업자가
 * 꺼져 있어 문자 통지는 {@code REQUESTED}로 남고, 이것이 운영 {@code disabled}와 같은 "문자가 닿은 증거 없음"이다. 시간이 흐른 것은 설정
 * 기한을 바꾸지 않고 저장된 기한 칸을 지난 시각으로 옮겨 흉내 낸다(작업자가 보는 것은 그 칸뿐).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.outbox.worker.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RequestJourneyTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RenotifyWorker renotifyWorker;
  @Autowired private UnconfirmedWorker unconfirmedWorker;
  @Autowired private ActionReader actions;
  @Autowired private RepairTransitions repairRules;
  @Autowired private PlatformTransactionManager transactionManager;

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
        VALUES (?, '9999999999', '여정 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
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
  }

  @Test
  void 하자_확인_문자를_끈_집주인_요청부터_재통지_미확인_뒤_늦은_답까지() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);

    UUID caseId = register();
    UUID request = request(caseId, "DEFECT_CONFIRM");
    // 문자를 끈 회원: 알림을 만든 시각부터 기다린다(문자 통지 없음)
    assertThat(row(request).get("first_notified_at")).isNotNull();
    assertThat(smsNotices(request)).isZero();

    elapseRenotify(request);
    renotifyWorker.runOnce(50);
    // 재통지는 서비스 안 알림만이고 만든 시각이 도달이라 미확인 기한이 바로 생긴다
    assertThat(smsNotices(request)).isZero();
    assertThat(row(request).get("unconfirmed_due_at")).isNotNull();
    assertThat(responseNotifications(landlord, request)).hasSize(2);

    elapseUnconfirmed(request);
    unconfirmedWorker.runOnce(50);
    unconfirmedWorker.runOnce(50);
    renotifyWorker.runOnce(50);

    assertThat(row(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    // 하자 확인 미확인은 수리 건을 대상으로 남아 수리 건 재계산에 들어간다(#689)
    assertThat(count("record.action", "type = 'MARK_UNCONFIRMED' AND repair_case_id = ?", caseId))
        .isEqualTo(1);
    assertThat(count("record.action", "type = 'RENOTIFY' AND response_request_id = ?", request))
        .isEqualTo(1);
    // 하자 인정이 상대 미확인이 되고, 행동 기록으로 다시 계산해도 같다(REP-10)
    assertThat(defectAck(caseId)).isEqualTo("UNCONFIRMED");
    assertThat(replayedDefectAck(caseId)).isEqualTo(AckState.UNCONFIRMED);
    // 요청한 세입자가 보는 것: 목록의 "확인 없음"·하자 인정 상대 미확인과 미확인 알림
    mvc.perform(get("/api/rooms/{id}/repair-cases", room).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].defect.ack").value("UNCONFIRMED"))
        .andExpect(
            jsonPath("$..waiting[?(@.kind == 'DEFECT_CONFIRM')].status").value("UNCONFIRMED"))
        .andExpect(
            jsonPath("$..waiting[?(@.kind == 'DEFECT_CONFIRM')].soloReason").value("UNCONFIRMED"));
    // 연결한 상대의 미확인: 양쪽 상세와 미확인 알림이 같은 이유 UNCONFIRMED("72시간 동안 답이 오지 않았어요")를 본다(#868)
    mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.defect.ack").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.defect.soloReason").value("UNCONFIRMED"));
    // 답할 집주인에게는 늦은 답 버튼이 그대로 보인다
    mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(landlord)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.defect.soloReason").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.availableActions[?(@ == 'respond')]").isNotEmpty());
    mvc.perform(get("/api/me/notifications").with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$[?(@.topic == 'REQUEST_UNCONFIRMED')].soloReason").value("UNCONFIRMED"))
        .andExpect(
            jsonPath("$[?(@.topic == 'REQUEST_UNCONFIRMED')].target.id").value(caseId.toString()));
    // 미확인 알림을 읽어도 읽음만 남고 요청·통지는 바뀌지 않는다(응답 필요 알림만 열람을 만든다)
    UUID unconfirmedNotice =
        jdbc.queryForObject(
            "SELECT id FROM state.in_app_notification WHERE member_id = ?"
                + " AND topic = 'REQUEST_UNCONFIRMED'",
            UUID.class,
            tenant);
    int viewedBefore =
        count("state.notice", "response_request_id = ? AND status = 'VIEWED'", request);
    read(tenant, unconfirmedNotice);
    assertThat(row(request)).containsEntry("status", "UNCONFIRMED");
    assertThat(count("state.notice", "response_request_id = ? AND status = 'VIEWED'", request))
        .isEqualTo(viewedBefore);
    assertThat(
            count(
                "state.in_app_notification",
                "member_id = ? AND topic = 'REQUEST_UNCONFIRMED'",
                tenant))
        .isEqualTo(1);
    // 수리는 하자 인정과 따로 시작할 수 있다(지금 repair 규칙, 미확인이 새로 여는 행동은 없음)
    action(tenant, "/api/repair-cases/{id}/start", caseId).andExpect(status().isOk());

    // 늦은 답: 답함이 되고 미확인이었던 사실(solo_reason)은 남는다
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "late-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    assertThat(row(request))
        .containsEntry("status", "ANSWERED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    assertThat(defectAck(caseId)).isEqualTo("ACK");
    assertThat(replayedDefectAck(caseId)).isEqualTo(AckState.ACK);
    // 늦은 답 뒤에는 하자 인정이 확인이라 상세에 미확인 이유를 두지 않는다
    mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.defect.soloReason").doesNotExist());
  }

  @Test
  void 연결_전_집주인의_하자_확인_미확인은_상세에_NOT_CONNECTED를_주고_뒤에_연결해도_그대로다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    UUID caseId = register();
    UUID request = request(caseId, "DEFECT_CONFIRM");
    elapseRenotify(request);
    renotifyWorker.runOnce(50);
    // 미확인이 되는 시각에 집주인은 초대만 받은 자리(연결 전)다
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    elapseUnconfirmed(request);
    unconfirmedWorker.runOnce(50);

    assertThat(row(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "NOT_CONNECTED");
    mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.defect.ack").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.defect.soloReason").value("NOT_CONNECTED"));
    // 뒤에 연결해도 미확인 때 정한 이유 그대로다(양쪽 같은 값, 지금 연결 상태로 다시 정하지 않음)
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', member_id = ?,"
            + " connected_at = CURRENT_TIMESTAMP WHERE room_record_id = ? AND side = 'LANDLORD'",
        landlord,
        room);
    for (UUID viewer : List.of(tenant, landlord)) {
      mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(viewer)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.defect.soloReason").value("NOT_CONNECTED"));
    }
  }

  @Test
  void 공유를_그만두면_기다리던_하자_확인은_닫혀_미확인_이유가_상세에_생기지_않는다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    UUID caseId = register();
    UUID request = request(caseId, "DEFECT_CONFIRM");
    elapseRenotify(request);
    renotifyWorker.runOnce(50);

    // 미확인 기한 전에 집주인이 공유를 그만둔다: 기다리던 요청은 닫혀 미확인이 되지 않는다(CONS-3 A-6)
    stopSharing(landlord);
    elapseUnconfirmed(request);
    unconfirmedWorker.runOnce(50);

    assertThat(row(request).get("status")).isNotEqualTo("UNCONFIRMED");
    for (UUID viewer : List.of(tenant, landlord)) {
      mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(viewer)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.defect.ack").value(not("UNCONFIRMED")))
          .andExpect(jsonPath("$.defect.soloReason").doesNotExist());
    }
  }

  @Test
  void 공유를_그만두기_전에_미확인이_된_이유는_그만둔_뒤에도_양쪽_상세에_남는다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    UUID caseId = register();
    UUID request = request(caseId, "DEFECT_CONFIRM");
    elapseRenotify(request);
    renotifyWorker.runOnce(50);
    elapseUnconfirmed(request);
    unconfirmedWorker.runOnce(50);
    assertThat(row(request)).containsEntry("status", "UNCONFIRMED");

    // 그만두기 전 기록은 양쪽에 보이고(03 3-1), 미확인 이유도 그 기록과 같이 보인다
    stopSharing(landlord);
    for (UUID viewer : List.of(tenant, landlord)) {
      mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(viewer)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.defect.ack").value("UNCONFIRMED"))
          .andExpect(jsonPath("$.defect.soloReason").value("UNCONFIRMED"));
    }
  }

  @Test
  void 종료_확인_문자를_켰지만_닿지_않으면_알림_읽음부터_세고_미확인이어도_혼자_끝낼_수_없다() throws Exception {
    UUID caseId = register();
    action(tenant, "/api/repair-cases/{id}/start", caseId).andExpect(status().isOk());
    action(tenant, "/api/repair-cases/{id}/request-close", caseId).andExpect(status().isOk());
    UUID request = request(caseId, "CLOSE_CONFIRM");

    // 문자는 넣었지만 닿은 증거가 없다: 시간이 지나도 기다림이 시작되지 않아 재통지·미확인이 없다
    assertThat(row(request).get("first_notified_at")).isNull();
    renotifyWorker.runOnce(50);
    unconfirmedWorker.runOnce(50);
    assertThat(row(request)).containsEntry("status", "WAITING");
    assertThat(count("record.action", "type = 'RENOTIFY' AND response_request_id = ?", request))
        .isZero();

    // 집주인이 첫 알림을 읽은 시각부터 센다
    read(landlord, responseNotifications(landlord, request).getFirst());
    assertThat(row(request).get("first_notified_at")).isNotNull();

    elapseRenotify(request);
    renotifyWorker.runOnce(50);
    assertThat(smsNotices(request)).isEqualTo(2); // 첫 통지 + 재통지 문자(둘 다 보내지 않음)
    assertThat(row(request).get("unconfirmed_due_at")).isNull();
    // 첫 알림을 다시 읽어도 재통지의 증거가 아니다. 재통지 알림을 읽어야 미확인 기한이 생긴다
    read(landlord, responseNotifications(landlord, request).getFirst());
    assertThat(row(request).get("unconfirmed_due_at")).isNull();
    read(landlord, responseNotifications(landlord, request).getLast());
    assertThat(row(request).get("unconfirmed_due_at")).isNotNull();

    elapseUnconfirmed(request);
    unconfirmedWorker.runOnce(50);

    assertThat(row(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.closeRequest.status").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.closeRequest.soloReason").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.status").value("CLOSE_WAIT"))
        .andExpect(jsonPath("$.availableActions[?(@ == 'close-alone')]").isEmpty());
    // 종료 확인 미확인은 수리 건 상태를 바꾸지 않아 대상이 응답 요청 그대로다(#370, #689)
    assertThat(
            count(
                "record.action", "type = 'MARK_UNCONFIRMED' AND response_request_id = ?", request))
        .isEqualTo(1);
    assertThat(count("record.action", "type = 'MARK_UNCONFIRMED' AND repair_case_id = ?", caseId))
        .isZero();
    // 수리 종료는 물을 상대가 처음부터 없을 때만 혼자 끝낸다(#113): 미확인은 표시만이다
    action(tenant, "/api/repair-cases/{id}/close-alone", caseId)
        .andExpect(status().is4xxClientError());
  }

  // ---- 돕는 것 ----

  private UUID register() throws Exception {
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
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions action(UUID member, String path, UUID caseId) throws Exception {
    return mvc.perform(
        post(path, caseId)
            .with(loginAs(member))
            .header("Idempotency-Key", "a-" + UUID.randomUUID()));
  }

  private void stopSharing(UUID member) throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/stop-sharing", room)
                .with(loginAs(member))
                .header("Idempotency-Key", "stop-" + UUID.randomUUID()))
        .andExpect(status().isOk());
  }

  private void read(UUID member, UUID notificationId) throws Exception {
    mvc.perform(post("/api/me/notifications/{id}/read", notificationId).with(loginAs(member)))
        .andExpect(status().isNoContent());
  }

  /** 첫 통지가 닿은 뒤 48시간이 지났다고 친다: 저장된 재통지 기한만 지난 시각으로 옮긴다. */
  private void elapseRenotify(UUID request) {
    jdbc.update(
        "UPDATE state.response_request SET renotify_due_at = ? WHERE id = ?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        request);
  }

  /** 재통지가 닿은 뒤 24시간이 지났다고 친다. */
  private void elapseUnconfirmed(UUID request) {
    jdbc.update(
        "UPDATE state.response_request SET unconfirmed_due_at = ? WHERE id = ?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        request);
  }

  private UUID request(UUID caseId, String kind) {
    return jdbc.queryForObject(
        "SELECT id FROM state.response_request WHERE repair_case_id = ? AND kind = ?",
        UUID.class,
        caseId,
        kind);
  }

  private Map<String, Object> row(UUID request) {
    return jdbc.queryForMap(
        "SELECT status, solo_reason, first_notified_at, unconfirmed_due_at"
            + " FROM state.response_request WHERE id = ?",
        request);
  }

  private String defectAck(UUID caseId) {
    return jdbc.queryForObject(
        "SELECT defect_ack FROM state.repair_case WHERE id = ?", String.class, caseId);
  }

  /** 이 수리 건의 행동 기록만으로 다시 계산한 하자 인정(REP-10, 공유 중단 뒤 상세가 쓰는 같은 규칙). */
  private AckState replayedDefectAck(UUID caseId) {
    // 행동 읽기는 트랜잭션 안에서만 부른다(MANDATORY)
    return new TransactionTemplate(transactionManager)
        .execute(s ->
            Replay.fold(repairRules, actions.findByTarget(ActionTarget.repairCase(caseId)))
                .defectAck());
  }

  private int smsNotices(UUID request) {
    return count("state.notice", "response_request_id = ? AND channel = 'SMS'", request);
  }

  /** 그 요청의 응답 필요 알림(만든 순서: 첫 통지, 재통지). */
  private List<UUID> responseNotifications(UUID member, UUID request) {
    return jdbc.queryForList(
        "SELECT a.id FROM state.in_app_notification a JOIN state.notice n ON n.id = a.notice_id"
            + " WHERE a.member_id = ? AND a.response_request_id = ? ORDER BY n.created_at",
        UUID.class,
        member,
        request);
  }

  private int count(String table, String where, Object arg) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE " + where, Integer.class, arg);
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
