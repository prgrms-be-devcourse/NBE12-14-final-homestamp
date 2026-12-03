package com.chilsuitjo.back.inspection.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.service.MemberPhoneHmacFill;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.service.NoticeWaitStart;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.notification.service.UnconfirmedWorker;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 기다리는 내 점검 확인 요청이 있어도 수신 거부(03 1-1 ②)·문자가 가지 않음(⑤)이면 [혼자 잠그기]가 열리는지(#83 (가) 7267644597, 06 4-7
 * {@code lock-alone}). 실제 기다림({@code JpaWaitService})·초대·그만 받기·다시 보내기 API와 DB로 본다. 세입자가 기준 측으로 점검을
 * 쓰고 확인 요청을 보낸다. 아웃박스 작업자는 꺼서 문자 결과는 테스트가 정한다.
 *
 * <p>혼자 잠근 뒤 기다림 그대로 남은 요청이 나중에 어떻게 끝나는지도 본다(#629 리뷰): 다시 초대해 미확인 작업자가 돌 때와 상대가 늦게 답할 때. 미확인 작업자는
 * 점검 확인을 켜고({@code InspectionUnconfirmedWorkerTest}와 같음) 테스트가 직접 한 번 돌린다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "test.notification.wait-service=jpa",
      "app.outbox.worker.enabled=false",
      "app.wait.unconfirmed-worker.kinds=INSPECTION_CONFIRM"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspectionLockAloneWaitingApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private MemberPhoneHmacFill memberHmacFill;
  @Autowired private UnconfirmedWorker unconfirmedWorker;
  @Autowired private NoticeWaitStart waitStart;
  @Autowired private NoticeRepository notices;
  @Autowired private PlatformTransactionManager transactionManager;

  private UUID room;
  private UUID tenant;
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
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', DATE '2026-03-01', 'LIVING', 'TENANT',
                CURRENT_TIMESTAMP, 0)
        """,
        room);
    tenant = member(newPhone());
    seat("TENANT", tenant, "CONNECTED");
    part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, (SELECT id FROM state.part_template ORDER BY sort_order LIMIT 1), '안방', '천장', 0,
               CURRENT_TIMESTAMP, 0
        """,
        part,
        room);
  }

  // ---- ② 수신 거부 ----

  @Test
  void 초대한_상대가_문자를_그만_받으면_기다리는_내_요청이_있어도_혼자_잠그고_요청은_기다림_그대로다() throws Exception {
    String phone = newPhone();
    UUID landlordSeat = invited(phone);
    UUID inspection = requestedWith(1);
    UUID request = myRequest(inspection);
    assertThat(requestStatus(request)).isEqualTo("WAITING");
    detail(inspection).andExpect(jsonPath("$.availableActions", not(hasItem("lock-alone"))));

    stop(landlordSeat, phone);
    assertThat(invitePhone(landlordSeat)).isNull();
    detail(inspection).andExpect(jsonPath("$.availableActions", hasItem("lock-alone")));

    lockAlone(inspection, "solo").andExpect(status().isOk());

    assertThat(inspectionValue(inspection, "status")).isEqualTo("LOCKED");
    assertThat(inspectionValue(inspection, "lock_reason")).isEqualTo("SOLO");
    assertThat(lockPayload(inspection)).contains("\"solo_reason\"", "\"OPTED_OUT\"");
    // 요청은 닫거나 미확인으로 바꾸지 않는다(03 1-1 ②, 상대가 나중에 오면 그 요청으로 답함)
    assertThat(requestStatus(request)).isEqualTo("WAITING");
  }

  @Test
  void 그만_받은_뒤_다른_번호로_다시_초대하면_수신_거부가_풀려_혼자_잠글_수_없다() throws Exception {
    String phone = newPhone();
    UUID landlordSeat = invited(phone);
    UUID inspection = requestedWith(1);
    stop(landlordSeat, phone);

    reinvite(newPhone());

    assertThat(invitePhone(landlordSeat)).isNotNull();
    detail(inspection).andExpect(jsonPath("$.availableActions", not(hasItem("lock-alone"))));
    lockAlone(inspection, "solo")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOLO_NOT_ALLOWED"));
    assertThat(inspectionValue(inspection, "status")).isEqualTo("REQUESTED");
  }

  // ---- ⑤ 문자가 가지 않음 ----

  @Test
  void 다시_보낸_문자도_최종_실패하면_기다리는_내_요청이_있어도_혼자_잠그고_요청은_기다림_그대로다() throws Exception {
    connectedLandlord();
    UUID inspection = requestedWith(1);
    UUID request = myRequest(inspection);
    // 첫 문자만 실패하면 아직 다시 보낼 수 있어 열리지 않는다
    UUID first = failFirstSms(request);
    lockAlone(inspection, "too-early")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOLO_NOT_ALLOWED"));

    failResend(first);

    detail(inspection).andExpect(jsonPath("$.availableActions", hasItem("lock-alone")));
    lockAlone(inspection, "solo").andExpect(status().isOk());

    assertThat(inspectionValue(inspection, "lock_reason")).isEqualTo("SOLO");
    assertThat(lockPayload(inspection)).contains("\"solo_reason\"", "\"SMS_UNDELIVERED\"");
    assertThat(requestStatus(request)).isEqualTo("WAITING");
  }

  @Test
  void 문자가_가지_않은_뒤_상대가_이_점검에_답했으면_혼자_잠글_수_없다() throws Exception {
    UUID landlord = connectedLandlord();
    UUID inspection = requestedWith(2);
    failResend(failFirstSms(myRequest(inspection)));
    detail(inspection).andExpect(jsonPath("$.availableActions", hasItem("lock-alone")));

    // 실패 시각 뒤의 상대 행동(항목 하나에 답함, 요청은 남은 항목 때문에 기다림 그대로)
    mvc.perform(
            post("/api/inspection-items/{id}/respond", firstItem(inspection))
                .with(loginAs(landlord))
                .header("Idempotency-Key", "answer-" + room)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    assertThat(requestStatus(myRequest(inspection))).isEqualTo("WAITING");

    lockAlone(inspection, "solo")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOLO_NOT_ALLOWED"));
  }

  // ---- 상대가 요청한 기다림은 그대로 막음 ----

  @Test
  void 내_요청은_열려도_상대가_요청한_확인이_기다리는_중이면_혼자_잠글_수_없다() throws Exception {
    connectedLandlord();
    UUID inspection = requestedWith(1);
    failResend(failFirstSms(myRequest(inspection)));
    detail(inspection).andExpect(jsonPath("$.availableActions", hasItem("lock-alone")));
    // 상대가 이 점검에 더한 항목의 확인 요청(이 측이 답할 차례)
    jdbc.update(
        "INSERT INTO state.response_request (id, room_record_id, kind, inspection_id,"
            + " requested_by_side, status, created_at, version)"
            + " VALUES (?, ?, 'INSPECTION_CONFIRM', ?, 'LANDLORD', 'WAITING', now(), 0)",
        UUID.randomUUID(),
        room,
        inspection);

    detail(inspection).andExpect(jsonPath("$.availableActions", not(hasItem("lock-alone"))));
    lockAlone(inspection, "solo")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOLO_NOT_ALLOWED"));
  }

  // ---- 혼자 잠근 뒤 남은 기다림 ----

  @Test
  void 혼자_잠근_뒤_다른_번호로_다시_초대해_문자가_닿아도_잠긴_점검의_요청은_새_번호에_잇지_않아_기다림이_시작되지_않는다() throws Exception {
    String phone = newPhone();
    UUID landlordSeat = invited(phone);
    UUID inspection = requestedWith(1);
    UUID request = myRequest(inspection);
    stop(landlordSeat, phone);
    lockAlone(inspection, "solo").andExpect(status().isOk());

    reinvite(newPhone());
    // 다시 초대가 잇는 것은 확인 요청 중인 점검과 상대 없음으로 혼자 잠근 점검뿐이다(JpaInspectionsAwaitingConfirm, #459). 수신
    // 거부로 잠근 점검은 주지 않는다. 새 번호로 간 초대
    // 문자는 호실 초대라 이 요청에 걸리지 않고, 이 요청의 통지는 모두 옛 번호 링크(REINVITED)다
    UUID invite = newestLiveSms(room);
    assertThat(
            jdbc.queryForObject(
                "SELECT response_request_id FROM state.notice WHERE id = ?", UUID.class, invite))
        .isNull();
    assertThat(liveSmsCount(request)).isZero();
    assertThat(reach(invite, Instant.now())).isFalse();
    unconfirmedWorker.runOnce(50);

    assertThat(requestValue(request, "status")).isEqualTo("WAITING");
    assertThat(requestValue(request, "first_notified_at")).isNull();
    assertThat(actionCount(inspection, "MARK_UNCONFIRMED")).isZero();
    assertThat(actionCount(inspection, "LOCK")).isEqualTo(1);
    assertThat(inspectionValue(inspection, "status")).isEqualTo("LOCKED");
  }

  @Test
  void 혼자_잠근_점검의_기다리는_요청이_미확인이_되어도_LOCK을_다시_남기지_않고_잠금_그대로다() throws Exception {
    // 위 테스트대로 수신 거부로 잠근 점검은 이 요청의 기다림이 시작될 길이 없다(#459도 상대 없음으로 잠근 점검만 다시 잇는다).
    // 그 길이 생겨도 깨지지 않게, 기다림이 시작되고 미확인 기한이 지난 상태를 직접 두고 미확인 작업자가 실패 없이 지나가는지 본다(#629 리뷰)
    String phone = newPhone();
    UUID landlordSeat = invited(phone);
    UUID inspection = requestedWith(1);
    UUID request = myRequest(inspection);
    stop(landlordSeat, phone);
    lockAlone(inspection, "solo").andExpect(status().isOk());
    reinvite(newPhone());
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = now() - interval '4 days',"
            + " renotify_due_at = now() - interval '2 days',"
            + " unconfirmed_due_at = now() - interval '1 minute' WHERE id = ?",
        request);

    unconfirmedWorker.runOnce(50);

    assertThat(requestValue(request, "status")).isEqualTo("UNCONFIRMED");
    assertThat(actionCount(inspection, "MARK_UNCONFIRMED")).isEqualTo(1);
    // 잠긴 점검이라 자동 잠금 판단(InspectionLock.decide)이 아무것도 하지 않는다: LOCK은 혼자 잠근 한 줄뿐
    assertThat(actionCount(inspection, "LOCK")).isEqualTo(1);
    assertThat(inspectionValue(inspection, "status")).isEqualTo("LOCKED");
    assertThat(inspectionValue(inspection, "lock_reason")).isEqualTo("SOLO");
    assertThat(lockPayload(inspection)).contains("\"OPTED_OUT\"");
    // 같은 기회는 다시 하지 않는다(다음 주기에 같은 실패가 되풀이되지 않음)
    unconfirmedWorker.runOnce(50);
    assertThat(actionCount(inspection, "MARK_UNCONFIRMED")).isEqualTo(1);
  }

  @Test
  void 상대_없이_혼자_잠근_점검을_초대해_열린_요청이_전달되고_미확인이_되어도_LOCK을_다시_남기지_않는다() throws Exception {
    // #459가 여는 길: 상대 없음으로 혼자 잠근 점검은 초대하면 확인 요청이 새로 열리고(잠금 그대로), 그 문자가 닿으면 기다림이 시작된다
    seat("LANDLORD", null, "EMPTY");
    UUID inspection = requestedWith(1);
    lockAlone(inspection, "solo").andExpect(status().isOk());
    assertThat(lockPayload(inspection)).contains("\"NO_COUNTERPART\"");

    invite(newPhone());
    UUID request = myRequest(inspection);
    assertThat(requestValue(request, "status")).isEqualTo("WAITING");
    UUID notice =
        jdbc.queryForObject(
            """
            SELECT n.id FROM state.notice n JOIN state.link l ON l.id = n.link_id
            WHERE n.response_request_id = ? AND n.channel = 'SMS' AND l.invalidated_at IS NULL
            """,
            UUID.class,
            request);
    assertThat(reach(notice, Instant.now())).isTrue();
    assertThat(requestValue(request, "first_notified_at")).isNotNull();
    // 재통지·미확인 기한이 지난 것으로 둔다(시간 경과 흉내, InspectionUnconfirmedWorkerTest와 같음)
    jdbc.update(
        "UPDATE state.response_request SET unconfirmed_due_at = now() - interval '1 minute'"
            + " WHERE id = ?",
        request);

    unconfirmedWorker.runOnce(50);

    assertThat(requestValue(request, "status")).isEqualTo("UNCONFIRMED");
    assertThat(actionCount(inspection, "MARK_UNCONFIRMED")).isEqualTo(1);
    assertThat(actionCount(inspection, "LOCK")).isEqualTo(1);
    assertThat(inspectionValue(inspection, "status")).isEqualTo("LOCKED");
    assertThat(inspectionValue(inspection, "lock_reason")).isEqualTo("SOLO");
    unconfirmedWorker.runOnce(50);
    assertThat(actionCount(inspection, "MARK_UNCONFIRMED")).isEqualTo(1);
  }

  @Test
  void 혼자_잠근_뒤_상대가_늦게_답하면_답이_남고_요청은_답함으로_닫히며_잠금은_그대로다() throws Exception {
    UUID landlord = connectedLandlord();
    UUID inspection = requestedWith(1);
    UUID request = myRequest(inspection);
    failResend(failFirstSms(request));
    lockAlone(inspection, "solo").andExpect(status().isOk());
    UUID item = firstItem(inspection);

    mvc.perform(
            post("/api/inspection-items/{id}/respond", item)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "late-" + room)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());

    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.inspection_item WHERE id = ?", String.class, item))
        .isEqualTo("ACK");
    // 그 방향에 확인 기다림 항목이 남지 않아 요청은 답함으로 닫힌다(03 H)
    assertThat(requestStatus(request)).isEqualTo("ANSWERED");
    assertThat(actionCount(inspection, "LOCK")).isEqualTo(1);
    assertThat(inspectionValue(inspection, "status")).isEqualTo("LOCKED");
    assertThat(inspectionValue(inspection, "lock_reason")).isEqualTo("SOLO");
    assertThat(lockPayload(inspection)).contains("\"SMS_UNDELIVERED\"");
  }

  // ---- 준비물 ----

  private void reinvite(String phone) throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/counterpart-phone", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "reinvite-" + room)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"" + phone + "\",\"consentVersion\":\"" + CURRENT + "\"}"))
        .andExpect(status().isOk());
  }

  /** 이 호실의 문자 통지 가운데 지금 유효한 링크로 간 마지막 것(다시 초대한 새 번호 문자). */
  private UUID newestLiveSms(UUID roomRecordId) {
    return jdbc.queryForObject(
        """
        SELECT n.id FROM state.notice n JOIN state.link l ON l.id = n.link_id
        WHERE n.room_record_id = ? AND n.channel = 'SMS' AND l.invalidated_at IS NULL
        ORDER BY n.created_at DESC, n.id DESC LIMIT 1
        """,
        UUID.class,
        roomRecordId);
  }

  /** 이 요청에 걸린 문자 통지 가운데 지금 유효한 링크로 간 것의 수. */
  private int liveSmsCount(UUID request) {
    return jdbc.queryForObject(
        """
        SELECT count(*) FROM state.notice n JOIN state.link l ON l.id = n.link_id
        WHERE n.response_request_id = ? AND n.channel = 'SMS' AND l.invalidated_at IS NULL
        """,
        Integer.class,
        request);
  }

  private Object requestValue(UUID request, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM state.response_request WHERE id = ?", Object.class, request);
  }

  /** 문자가 {@code at}에 전달됐다(전달 결과 조회가 하는 일, {@code ConnectedRenotifyTest}와 같음). */
  private boolean reach(UUID noticeId, Instant at) {
    return Boolean.TRUE.equals(
        new TransactionTemplate(transactionManager)
            .execute(status -> {
              waitStart.lockRoomOf(noticeId);
              Notice notice = notices.findForUpdate(noticeId).orElseThrow();
              notice.markSent(
                  "fake-" + noticeId,
                  at.minusSeconds(2),
                  at.minusSeconds(1),
                  at.plus(Duration.ofDays(3)));
              notice.markDelivered(at);
              return waitStart.reached(notice, at);
            }));
  }

  private int actionCount(UUID inspection, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE inspection_id = ? AND type = ?",
        Integer.class,
        inspection,
        type);
  }

  /** 집주인 자리를 실제 초대 API로 초대됨으로 만든다. */
  private UUID invited(String phone) throws Exception {
    UUID seat = seat("LANDLORD", null, "EMPTY");
    invite(phone);
    return seat;
  }

  /** 이미 있는 빈 집주인 자리를 실제 초대 API로 초대한다(호실 초대). */
  private void invite(String phone) throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/invite", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "invite-" + room)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"phone\":\""
                        + phone
                        + "\",\"consentVersion\":\""
                        + CURRENT
                        + "\",\"record\":null}"))
        .andExpect(status().isOk());
  }

  /** 그 자리로 보낸 링크에서 문자를 그만 받는다({@code links/stop}). 발급된 토큰 원문은 저장되지 않아 같은 자리·번호의 링크를 하나 더 넣어 누른다. */
  private void stop(UUID seat, String phone) throws Exception {
    // 번호 잠금 회원 확인은 HMAC을 채우지 않은 회원이 하나라도 있으면 실패한다(#462). 다른 테스트가 넣은 행까지 채운다
    memberHmacFill.fillAll();
    String token = LinkToken.newToken();
    jdbc.update(
        """
        INSERT INTO state.link (id, room_record_id, party_id, issued_by_member_id, kind, token_hash,
          phone_hmac, created_at, version)
        VALUES (?, ?, ?, ?, 'INVITE', ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        seat,
        tenant,
        LinkToken.hash(token),
        phoneHmacs.phoneHmac(phone));
    mvc.perform(
            post("/api/public/links/stop")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"))
        .andExpect(status().isNoContent());
  }

  private UUID connectedLandlord() {
    UUID landlord = member(newPhone());
    seat("LANDLORD", landlord, "CONNECTED");
    return landlord;
  }

  /** 확인 요청이 만든 첫 문자 통지를 최종 실패로 둔다(작업자·전달 결과 조회가 만드는 결과만 둠). */
  private UUID failFirstSms(UUID request) {
    UUID notice =
        jdbc.queryForObject(
            "SELECT id FROM state.notice WHERE response_request_id = ? AND channel = 'SMS'",
            UUID.class,
            request);
    markFailed(notice);
    return notice;
  }

  /** 실제 다시 보내기 API로 다시 보내고, 그 통지도 최종 실패로 둔다. */
  private void failResend(UUID failed) throws Exception {
    String body =
        mvc.perform(
                post("/api/notices/{id}/resend", failed)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "resend-" + failed))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    markFailed(UUID.fromString(body.replaceAll(".*\"noticeId\":\"([^\"]+)\".*", "$1")));
  }

  private void markFailed(UUID notice) {
    jdbc.update(
        "UPDATE state.notice SET status = 'FAILED', failed_at = now() WHERE id = ?", notice);
  }

  private UUID myRequest(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT id FROM state.response_request WHERE inspection_id = ? AND requested_by_side ="
            + " 'TENANT'",
        UUID.class,
        inspection);
  }

  private String requestStatus(UUID request) {
    return jdbc.queryForObject(
        "SELECT status FROM state.response_request WHERE id = ?", String.class, request);
  }

  private UUID requestedWith(int count) throws Exception {
    UUID inspection =
        created(
            mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "start-" + room)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_IN\"}")));
    for (int i = 0; i < count; i++) {
      created(
          mvc.perform(
              post("/api/inspections/{id}/items", inspection)
                  .with(loginAs(tenant))
                  .header("Idempotency-Key", "item" + i + "-" + room)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      "{\"roomPartId\":\""
                          + part
                          + "\",\"description\":\"벽지 찢어짐\",\"uploadTickets\":[]}")));
    }
    mvc.perform(
            post("/api/inspections/{id}/request-confirm", inspection)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "request-" + room))
        .andExpect(status().isOk());
    return inspection;
  }

  private ResultActions lockAlone(UUID inspection, String key) throws Exception {
    return mvc.perform(
        post("/api/inspections/{id}/lock-alone", inspection)
            .with(loginAs(tenant))
            .header("Idempotency-Key", key + "-" + room));
  }

  private ResultActions detail(UUID inspection) throws Exception {
    return mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(tenant)));
  }

  private UUID firstItem(UUID inspection) {
    return jdbc.queryForList(
            "SELECT id FROM state.inspection_item WHERE inspection_id = ? ORDER BY id",
            UUID.class,
            inspection)
        .getFirst();
  }

  private String inspectionValue(UUID inspection, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM state.inspection WHERE id = ?", String.class, inspection);
  }

  private String lockPayload(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT payload::text FROM record.action WHERE inspection_id = ? AND type = 'LOCK'",
        String.class,
        inspection);
  }

  private String invitePhone(UUID seat) {
    return jdbc.queryForObject(
        "SELECT invite_phone FROM state.party WHERE id = ?", String.class, seat);
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private UUID member(String verifiedPhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member
          (id, display_name, phone, phone_verified_at, sms_enabled, status, created_at, version)
        VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, true, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        verifiedPhone);
    return id;
  }

  private UUID seat(String side, UUID memberId, String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        status,
        status);
    return id;
  }

  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
