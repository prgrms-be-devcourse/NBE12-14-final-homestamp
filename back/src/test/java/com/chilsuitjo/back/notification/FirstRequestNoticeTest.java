package com.chilsuitjo.back.notification;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.RequestHandle;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.InAppResponseNotices;
import com.chilsuitjo.back.notification.service.NoticeWaitStart;
import com.chilsuitjo.back.notification.service.WaitService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
 * SV-04·NOTI-1: 연결된 상대에게 열린 새 요청의 첫 통지(문자와 서비스 안 "응답 필요" 알림)와 그 알림의 읽음. 실제 API·pipeline·DB 응답
 * 요청({@code JpaWaitService})·아웃박스·알림함으로 본다. 설정은 {@code RepairWaitJpaFlowTest}와 같아 컨텍스트를 같이 쓴다.
 * {@link #roomNotices()}는 문자 통지만, {@link #inAppNotices()}는 서비스 안 알림 통지만 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FirstRequestNoticeTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private NoticeRepository notices;
  @Autowired private NoticeWaitStart waitStart;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private WaitService waitService;
  @Autowired private ActionRequestContext requestContext;
  @Autowired private InAppResponseNotices inAppResponses;
  @Autowired private ResponseRequestRepository requests;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID landlordParty;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = insertRoom();
    tenant = member(true);
    landlord = member(true);
    part = part();
    seat(PartySide.TENANT, tenant, "CONNECTED");
    landlordParty = seat(PartySide.LANDLORD, landlord, "CONNECTED");
  }

  @Test
  void 하자를_등록하면_연결된_집주인에게만_요청_문자_통지가_하나_생기고_닿기_전에는_기다림이_시작되지_않는다() throws Exception {
    UUID caseId =
        register("reg-1")
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString()
            .transform(FirstRequestNoticeTest::idOf);

    Map<String, Object> request = request(caseId, "DEFECT_CONFIRM");
    List<Map<String, Object>> rows = roomNotices();
    assertThat(rows)
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("kind", "REQUEST")
                .containsEntry("channel", "SMS")
                .containsEntry("status", "REQUESTED")
                .containsEntry("recipient_party_id", landlordParty)
                .containsEntry("response_request_id", request.get("id"))
                .containsEntry("link_id", null));
    assertThat(outboxOf((UUID) rows.getFirst().get("id"))).isEqualTo(1);
    assertThat(request.get("first_notified_at")).isNull();
    // 문자를 켠 회원에게도 서비스 안 알림이 간다(문자는 더하는 채널, 03 K "문자로도 받기")
    assertThat(inAppNotices())
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("kind", "REQUEST")
                .containsEntry("status", "REQUESTED")
                .containsEntry("recipient_party_id", landlordParty)
                .containsEntry("response_request_id", request.get("id"))
                .containsEntry("delivered_at", null));
    assertThat(inbox(landlord))
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("kind", "RESPONSE")
                .containsEntry("topic", null)
                .containsEntry("room_record_id", room)
                .containsEntry("response_request_id", request.get("id"))
                .containsEntry("target_kind", "REPAIR_CASE")
                .containsEntry("target_id", caseId)
                .containsEntry("read_at", null));
    assertThat(inbox(tenant)).isEmpty();

    // 전달 결과 조회가 하는 일: 통지가 닿으면 그 시각부터 기다림이 시작된다
    Instant at = Instant.parse("2026-11-29T01:00:00Z");
    UUID noticeId = (UUID) rows.getFirst().get("id");
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          waitStart.lockRoomOf(noticeId);
          Notice notice = notices.findById(noticeId).orElseThrow();
          assertThat(waitStart.reached(notice, at)).isTrue();
        });
    assertThat(request(caseId, "DEFECT_CONFIRM").get("first_notified_at")).isNotNull();
  }

  @Test
  void 같은_키로_다시_보내도_통지는_하나다() throws Exception {
    register("reg-same").andExpect(status().isCreated());
    register("reg-same").andExpect(status().is2xxSuccessful());

    assertThat(roomNotices()).hasSize(1);
    assertThat(inAppNotices()).hasSize(1);
    assertThat(inbox(landlord)).hasSize(1);
  }

  @Test
  void 이미_열린_요청에_묶이면_새_통지가_없다() throws Exception {
    UUID caseId = idOf(register("reg-2").andReturn().getResponse().getContentAsString());
    assertThat(roomNotices()).hasSize(1);

    RequestHandle again =
        openWithin(
            RequestKind.DEFECT_CONFIRM,
            RequestTarget.of(TargetKind.REPAIR_CASE, caseId),
            PartySide.TENANT);

    assertThat(again.created()).isFalse();
    assertThat(again.requestId()).isEqualTo(request(caseId, "DEFECT_CONFIRM").get("id"));
    assertThat(roomNotices()).hasSize(1);
    assertThat(inAppNotices()).hasSize(1);
    assertThat(inbox(landlord)).hasSize(1);
  }

  @Test
  void 공유를_그만둔_세입자에게도_거주_종료_요청은_통지한다() {
    UUID tenantParty =
        jdbc.queryForObject(
            "SELECT id FROM state.party WHERE room_record_id = ? AND side = 'TENANT'",
            UUID.class,
            room);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        tenantParty);

    // 그만둔 사람도 거주 종료 요청에는 답한다(03 B, 1-1 ④ 예외)
    RequestHandle opened =
        openWithin(RequestKind.END_REQUEST, RequestTarget.roomRecord(room), PartySide.LANDLORD);

    assertThat(opened.created()).isTrue();
    assertThat(roomNotices())
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("recipient_party_id", tenantParty)
                .containsEntry("response_request_id", opened.requestId()));
    // 호실 기록 자체가 대상인 요청이라 이동할 대상은 그 호실 기록이다
    assertThat(inbox(tenant))
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("response_request_id", opened.requestId())
                .containsEntry("target_kind", "ROOM_RECORD")
                .containsEntry("target_id", room));
  }

  @Test
  void 같이_확인한_뒤_고치면_고친_내용_확인_요청에도_첫_통지가_하나_가고_다시_고쳐_묶이면_더하지_않는다() throws Exception {
    UUID caseId = idOf(register("reg-c").andReturn().getResponse().getContentAsString());
    respondDefect(caseId).andExpect(status().isOk());
    int before = roomNotices().size(); // 하자 확인 통지

    correct(caseId, "c1", "물이 새요").andExpect(status().isOk());

    Map<String, Object> request = request(caseId, "CORRECTION_CONFIRM");
    assertThat(roomNotices())
        .hasSize(before + 1)
        .last()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("kind", "REQUEST")
                .containsEntry("recipient_party_id", landlordParty)
                .containsEntry("response_request_id", request.get("id")));

    // 같은 기록을 또 고치면 같은 요청에 묶인다(기한만 다시 셈, 03 1-4)
    correct(caseId, "c2", "물이 많이 새요").andExpect(status().isOk());

    assertThat(request(caseId, "CORRECTION_CONFIRM").get("id")).isEqualTo(request.get("id"));
    assertThat(roomNotices()).hasSize(before + 1);
    assertThat(inbox(landlord))
        .hasSize(2)
        .last()
        .satisfies(row -> assertThat(row).containsEntry("response_request_id", request.get("id")));
  }

  @Test
  void 문자를_끈_집주인에게는_서비스_안_알림만_가고_알림을_만든_시각부터_기다리되_전달로_적지_않는다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);

    UUID caseId = idOf(register("reg-3").andReturn().getResponse().getContentAsString());

    assertThat(roomNotices()).isEmpty();
    Map<String, Object> notice = inAppNotices().getFirst();
    assertThat(notice).containsEntry("status", "REQUESTED").containsEntry("delivered_at", null);
    Map<String, Object> waiting =
        jdbc.queryForMap(
            "SELECT status, first_notified_at, renotify_due_at FROM state.response_request"
                + " WHERE repair_case_id = ? AND kind = 'DEFECT_CONFIRM'",
            caseId);
    assertThat(waiting)
        .containsEntry("status", "WAITING")
        .containsEntry("first_notified_at", notice.get("created_at"));
    assertThat(((java.sql.Timestamp) waiting.get("renotify_due_at")).toInstant())
        .isEqualTo(
            ((java.sql.Timestamp) notice.get("created_at")).toInstant().plusSeconds(48 * 3600));
    assertThat(inbox(landlord).getFirst()).containsEntry("created_at", notice.get("created_at"));
  }

  @Test
  void 공유를_그만둔_집주인에게는_종료_확인_요청도_통지도_만들지_않는다() throws Exception {
    UUID caseId = idOf(register("reg-4").andReturn().getResponse().getContentAsString());
    act(caseId, tenant, "start").andExpect(status().isOk());
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        landlordParty);
    int before = roomNotices().size();

    // 상대가 공유를 그만둔 동안 종료 요청은 종료 확인 대기로 남고 확인 요청은 열지 않는다(#314 (iii), #569). 그래서 통지도 없다
    act(caseId, tenant, "request-close").andExpect(status().isOk());

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.response_request WHERE repair_case_id = ?"
                    + " AND kind = 'CLOSE_CONFIRM'",
                Integer.class,
                caseId))
        .isZero();
    assertThat(roomNotices()).hasSize(before);
    // 공유를 그만두기 전에 연 하자 확인 알림과 수리 시작 알려 줌(REPAIR_STARTED, #G1)뿐
    assertThat(inbox(landlord)).hasSize(2);
  }

  @Test
  void 초대만_한_자리에는_이_경로가_통지를_넣지_않는다() throws Exception {
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL,"
            + " invite_phone = '01012345678' WHERE id = ?",
        landlordParty);

    register("reg-5").andExpect(status().isCreated());

    assertThat(roomNotices()).isEmpty();
    assertThat(inAppNotices()).isEmpty();
    assertThat(inbox(landlord)).isEmpty();
  }

  @Test
  void 통지를_넣다_실패하면_요청과_원인_행동도_함께_되돌아간다() throws Exception {
    // 이 호실의 통지만 실패시키는 트리거. 이름에 호실을 넣어 다른 테스트와 겹치지 않게 하고, 함수까지 지운다
    String name = "sv04_fail_" + room.toString().replace("-", "");
    jdbc.execute(
        "CREATE FUNCTION state."
            + name
            + "() RETURNS trigger AS $$ BEGIN"
            + " IF NEW.room_record_id = '"
            + room
            + "' THEN RAISE EXCEPTION 'sv04 test'; END IF;"
            + " RETURN NEW; END $$ LANGUAGE plpgsql");
    jdbc.execute(
        "CREATE TRIGGER "
            + name
            + " BEFORE INSERT ON state.notice FOR EACH ROW"
            + " EXECUTE FUNCTION state."
            + name
            + "()");
    try {
      register("reg-6").andExpect(status().is5xxServerError());
    } finally {
      jdbc.execute("DROP TRIGGER " + name + " ON state.notice");
      jdbc.execute("DROP FUNCTION state." + name + "()");
    }

    assertThat(count("state.repair_case")).isZero();
    assertThat(count("state.response_request")).isZero();
    assertThat(count("record.action")).isZero();
    assertThat(roomNotices()).isEmpty();
    assertThat(inAppNotices()).isEmpty();
    assertThat(inbox(landlord)).isEmpty();
  }

  @Test
  void 응답_필요_알림을_처음_읽으면_그_통지가_열람이_되고_그때부터_기다리지만_요청은_답한_것이_아니다() throws Exception {
    UUID caseId = idOf(register("read-1").andReturn().getResponse().getContentAsString());
    UUID notification = (UUID) inbox(landlord).getFirst().get("id");

    // 문자가 아직 가지 않은 상태(운영 문자 꺼짐과 같음)에서 알림을 연다
    read(landlord, notification).andExpect(status().isNoContent());

    Object readAt = inbox(landlord).getFirst().get("read_at");
    assertThat(readAt).isNotNull();
    assertThat(inAppNotices().getFirst())
        .containsEntry("status", "VIEWED")
        .containsEntry("viewed_at", readAt)
        .containsEntry("delivered_at", null);
    assertThat(roomNotices().getFirst()).containsEntry("status", "REQUESTED"); // 문자 통지는 그대로
    assertThat(request(caseId, "DEFECT_CONFIRM"))
        .containsEntry("status", "WAITING")
        .containsEntry("first_notified_at", readAt);
    assertThat(count("record.action")).isEqualTo(1); // 읽음은 행동이 아니다(하자 등록 하나뿐)

    // 다시 읽어도 처음 시각 그대로다
    read(landlord, notification).andExpect(status().isNoContent());
    assertThat(inbox(landlord).getFirst()).containsEntry("read_at", readAt);
    assertThat(inAppNotices().getFirst()).containsEntry("viewed_at", readAt);
    assertThat(request(caseId, "DEFECT_CONFIRM")).containsEntry("first_notified_at", readAt);
  }

  @Test
  void 문자가_먼저_닿았으면_읽음이_기다림을_늦추지_않고_읽음이_먼저면_더_이른_문자_전달로_당긴다() throws Exception {
    UUID first = idOf(register("race-1").andReturn().getResponse().getContentAsString());
    Instant delivered = Instant.parse("2026-11-29T01:00:00Z");
    reach((UUID) roomNotices().getFirst().get("id"), delivered);
    read(landlord, (UUID) inbox(landlord).getFirst().get("id")).andExpect(status().isNoContent());
    assertThat(firstNotifiedAt(first)).isEqualTo(delivered);

    UUID second = idOf(register("race-2").andReturn().getResponse().getContentAsString());
    UUID secondSms = (UUID) roomNotices().getLast().get("id");
    read(landlord, (UUID) inbox(landlord).getLast().get("id")).andExpect(status().isNoContent());
    Instant readAt = firstNotifiedAt(second);
    reach(secondSms, delivered); // 처리 순서가 뒤바뀌어 더 이른 전달이 늦게 옴
    assertThat(firstNotifiedAt(second)).isEqualTo(delivered).isBefore(readAt);
  }

  @Test
  void 답한_요청의_알림을_읽으면_읽음만_남고_통지와_요청은_그대로다() throws Exception {
    UUID caseId = idOf(register("read-2").andReturn().getResponse().getContentAsString());
    respondDefect(caseId).andExpect(status().isOk());

    read(landlord, (UUID) inbox(landlord).getFirst().get("id")).andExpect(status().isNoContent());

    assertThat(inbox(landlord).getFirst().get("read_at")).isNotNull();
    assertThat(inAppNotices().getFirst()).containsEntry("status", "REQUESTED");
    assertThat(request(caseId, "DEFECT_CONFIRM"))
        .containsEntry("status", "ANSWERED")
        .containsEntry("first_notified_at", null);
  }

  @Test
  void 다른_회원의_알림이나_지워진_알림은_404이고_아무것도_바꾸지_않는다() throws Exception {
    UUID caseId = idOf(register("read-3").andReturn().getResponse().getContentAsString());
    UUID notification = (UUID) inbox(landlord).getFirst().get("id");

    read(tenant, notification).andExpect(status().isNotFound());
    assertThat(inbox(landlord).getFirst()).containsEntry("read_at", null);
    assertThat(inAppNotices().getFirst()).containsEntry("status", "REQUESTED");

    // 탈퇴의 알림 삭제(MemberNotifications.deleteAllOf)나 만료 정리로 지워진 뒤
    jdbc.update("DELETE FROM state.in_app_notification WHERE id = ?", notification);
    read(landlord, notification).andExpect(status().isNotFound());
    assertThat(inAppNotices().getFirst()).containsEntry("status", "REQUESTED");
    assertThat(request(caseId, "DEFECT_CONFIRM")).containsEntry("first_notified_at", null);
  }

  @Test
  void 응답_필요_알림_읽음은_호실_행을_먼저_잠그고_기다린다() throws Exception {
    register("lock-1").andExpect(status().isCreated());
    UUID notification = (UUID) inbox(landlord).getFirst().get("id");
    CountDownLatch locked = new CountDownLatch(1);
    java.util.concurrent.atomic.AtomicInteger holderPid =
        new java.util.concurrent.atomic.AtomicInteger();
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> holder =
          pool.submit(() ->
              new TransactionTemplate(transactionManager)
                  .executeWithoutResult(status -> {
                    jdbc.queryForObject(
                        "SELECT id FROM state.room_record WHERE id = ? FOR UPDATE",
                        UUID.class,
                        room);
                    holderPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    locked.countDown();
                    await(release);
                  }));
      await(locked);
      Future<?> reader =
          pool.submit(() -> {
            read(landlord, notification).andExpect(status().isNoContent());
            return null;
          });
      waitUntilBlockedBy(holderPid.get());
      assertThat(inbox(landlord).getFirst()).containsEntry("read_at", null);

      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
      reader.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    assertThat(inbox(landlord).getFirst().get("read_at")).isNotNull();
    assertThat(inAppNotices().getFirst()).containsEntry("status", "VIEWED");
  }

  @Test
  void 읽음_뒤_통지를_바꾸다_실패하면_읽음도_되돌아간다() throws Exception {
    UUID caseId = idOf(register("read-4").andReturn().getResponse().getContentAsString());
    UUID notification = (UUID) inbox(landlord).getFirst().get("id");
    String name = "noti1_read_fail_" + room.toString().replace("-", "");
    jdbc.execute(
        "CREATE FUNCTION state."
            + name
            + "() RETURNS trigger AS $$ BEGIN"
            + " IF NEW.room_record_id = '"
            + room
            + "' THEN RAISE EXCEPTION 'noti1 test'; END IF;"
            + " RETURN NEW; END $$ LANGUAGE plpgsql");
    jdbc.execute(
        "CREATE TRIGGER "
            + name
            + " BEFORE UPDATE ON state.response_request FOR EACH ROW"
            + " EXECUTE FUNCTION state."
            + name
            + "()");
    try {
      read(landlord, notification).andExpect(status().is5xxServerError());
    } finally {
      jdbc.execute("DROP TRIGGER " + name + " ON state.response_request");
      jdbc.execute("DROP FUNCTION state." + name + "()");
    }

    assertThat(inbox(landlord).getFirst()).containsEntry("read_at", null);
    assertThat(inAppNotices().getFirst()).containsEntry("status", "REQUESTED");
    assertThat(request(caseId, "DEFECT_CONFIRM")).containsEntry("first_notified_at", null);
    read(landlord, notification).andExpect(status().isNoContent()); // 다시 읽으면 처리된다
    assertThat(request(caseId, "DEFECT_CONFIRM").get("first_notified_at")).isNotNull();
  }

  @Test
  void 문자를_끈_회원이_알림을_읽으면_통지는_열람이_되고_기다림은_만든_시각_그대로다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    UUID caseId = idOf(register("read-off").andReturn().getResponse().getContentAsString());
    Instant created = firstNotifiedAt(caseId);

    read(landlord, (UUID) inbox(landlord).getFirst().get("id")).andExpect(status().isNoContent());

    assertThat(inAppNotices().getFirst()).containsEntry("status", "VIEWED");
    assertThat(firstNotifiedAt(caseId)).isEqualTo(created);
  }

  @Test
  void 미확인_요청의_알림을_읽으면_통지는_열람이_되고_기한은_그대로다() throws Exception {
    jdbc.update("UPDATE state.member SET sms_enabled = false WHERE id = ?", landlord);
    UUID caseId = idOf(register("read-unconf").andReturn().getResponse().getContentAsString());
    jdbc.update(
        "UPDATE state.response_request SET status = 'UNCONFIRMED',"
            + " unconfirmed_due_at = renotify_due_at + interval '24 hours'"
            + " WHERE repair_case_id = ? AND kind = 'DEFECT_CONFIRM'",
        caseId);
    Map<String, Object> before = dues(caseId);

    read(landlord, (UUID) inbox(landlord).getFirst().get("id")).andExpect(status().isNoContent());

    assertThat(inAppNotices().getFirst()).containsEntry("status", "VIEWED");
    assertThat(dues(caseId)).isEqualTo(before);
  }

  @Test
  void 받는_회원이_탈퇴했으면_알림도_통지도_만들지_않고_요청만_연다() throws Exception {
    jdbc.update(
        "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        landlord);

    UUID caseId = idOf(register("gone").andReturn().getResponse().getContentAsString());

    assertThat(request(caseId, "DEFECT_CONFIRM"))
        .containsEntry("status", "WAITING")
        .containsEntry("first_notified_at", null);
    assertThat(inbox(landlord)).isEmpty();
    assertThat(inAppNotices()).isEmpty();
    assertThat(roomNotices()).isEmpty();
  }

  private Map<String, Object> dues(UUID caseId) {
    return jdbc.queryForMap(
        "SELECT status, first_notified_at, renotify_due_at, unconfirmed_due_at"
            + " FROM state.response_request WHERE repair_case_id = ? AND kind = 'DEFECT_CONFIRM'",
        caseId);
  }

  @Test
  void 알림은_자기_통지_하나를_가리키고_첫_알림을_읽어도_같은_요청의_재통지_통지는_그대로다() throws Exception {
    UUID caseId = idOf(register("link-1").andReturn().getResponse().getContentAsString());
    UUID requestId = (UUID) request(caseId, "DEFECT_CONFIRM").get("id");
    assertThat(inbox(landlord).getFirst())
        .containsEntry("notice_id", inAppNotices().getFirst().get("id"));

    // 같은 요청의 재통지 알림(SV-25가 만들 것을 테스트가 대신 만든다)
    Instant later = Instant.now().plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status ->
            inAppResponses.notify(
                requests.findById(requestId).orElseThrow(),
                NoticeKind.RENOTIFY,
                landlordParty,
                landlord,
                later));
    List<Map<String, Object>> inApp = inAppNotices();
    assertThat(inApp).extracting(row -> row.get("kind")).containsExactly("REQUEST", "RENOTIFY");
    assertThat(inbox(landlord).getLast()).containsEntry("notice_id", inApp.getLast().get("id"));

    read(landlord, (UUID) inbox(landlord).getFirst().get("id")).andExpect(status().isNoContent());
    assertThat(inAppNotices())
        .extracting(row -> row.get("status"))
        .containsExactly("VIEWED", "REQUESTED");
    assertThat(dues(caseId)).containsEntry("unconfirmed_due_at", null);

    // 재통지 알림을 읽으면 그 통지만 열람이 되고 미확인 기한이 생긴다(재통지가 닿음)
    read(landlord, (UUID) inbox(landlord).getLast().get("id")).andExpect(status().isNoContent());
    assertThat(inAppNotices())
        .extracting(row -> row.get("status"))
        .containsExactly("VIEWED", "VIEWED");
    assertThat(dues(caseId).get("unconfirmed_due_at")).isNotNull();
  }

  @Test
  void 응답_필요_알림은_통지를_가리켜야_하고_다른_종류는_가리킬_수_없다() throws Exception {
    register("ck-1").andExpect(status().isCreated());
    UUID notification = (UUID) inbox(landlord).getFirst().get("id");

    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            jdbc.update(
                "UPDATE state.in_app_notification SET notice_id = NULL WHERE id = ?", notification))
        .hasMessageContaining("ck_in_app_notice_kind");
  }

  private ResultActions read(UUID memberId, UUID notificationId) throws Exception {
    return mvc.perform(
        post("/api/me/notifications/{id}/read", notificationId).with(loginAs(memberId)));
  }

  /** 전달 결과 조회가 하는 일: 그 문자 통지가 {@code at}에 닿았다. */
  private void reach(UUID noticeId, Instant at) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          waitStart.lockRoomOf(noticeId);
          waitStart.reached(notices.findById(noticeId).orElseThrow(), at);
        });
  }

  private Instant firstNotifiedAt(UUID caseId) {
    return ((java.sql.Timestamp) request(caseId, "DEFECT_CONFIRM").get("first_notified_at"))
        .toInstant();
  }

  /** 호실 행을 쥔 세션({@code holderPid})을 기다리는 세션이 생길 때까지 본다(다른 테스트의 대기와 섞이지 않게 쥔 쪽으로 좁힘). */
  private void waitUntilBlockedBy(int holderPid) throws InterruptedException {
    for (int i = 0; i < 100; i++) {
      Integer waiting =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY (pg_blocking_pids(pid))",
              Integer.class,
              holderPid);
      if (waiting != null && waiting > 0) {
        return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("읽음이 호실 잠금을 기다리지 않았어요");
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new AssertionError("기다림 시간 초과");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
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

  private ResultActions respondDefect(UUID caseId) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/respond", caseId)
            .with(loginAs(landlord))
            .header("Idempotency-Key", "ack-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"));
  }

  private ResultActions correct(UUID caseId, String key, String description) throws Exception {
    return mvc.perform(
        post("/api/corrections")
            .with(loginAs(tenant))
            .header("Idempotency-Key", key + "-" + caseId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"targetKind\":\"REPAIR_CASE\",\"targetId\":\""
                    + caseId
                    + "\",\"changes\":[{\"field\":\"description\",\"newValue\":\""
                    + description
                    + "\"}],\"reason\":\"오타\"}"));
  }

  private ResultActions act(UUID caseId, UUID memberId, String action) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/" + action, caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", action + "-" + UUID.randomUUID()));
  }

  /** 도메인 save 안에서 부르는 것처럼 행동 시각을 둔 트랜잭션에서 요청을 연다. */
  private RequestHandle openWithin(RequestKind kind, RequestTarget target, PartySide side) {
    return new TransactionTemplate(transactionManager)
        .execute(status ->
            RequestContextTestSupport.within(
                requestContext,
                Instant.parse("2026-11-29T00:00:00Z"),
                () -> waitService.open(new OpenRequestCommand(room, kind, target, side))));
  }

  private static UUID idOf(String body) {
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private Map<String, Object> request(UUID caseId, String kind) {
    return jdbc.queryForMap(
        "SELECT id, status, first_notified_at FROM state.response_request"
            + " WHERE repair_case_id = ? AND kind = ?",
        caseId,
        kind);
  }

  private List<Map<String, Object>> roomNotices() {
    return jdbc.queryForList(
        "SELECT id, kind, channel, status, recipient_party_id, response_request_id, link_id"
            + " FROM state.notice WHERE room_record_id = ? AND channel = 'SMS' ORDER BY created_at",
        room);
  }

  private List<Map<String, Object>> inAppNotices() {
    return jdbc.queryForList(
        "SELECT id, kind, status, recipient_party_id, response_request_id, delivered_at,"
            + " viewed_at, created_at FROM state.notice"
            + " WHERE room_record_id = ? AND channel = 'IN_APP' ORDER BY created_at",
        room);
  }

  private List<Map<String, Object>> inbox(UUID memberId) {
    return jdbc.queryForList(
        "SELECT id, kind, topic, room_record_id, response_request_id, notice_id, target_kind,"
            + " target_id, read_at, created_at FROM state.in_app_notification WHERE member_id = ?"
            + " ORDER BY created_at",
        memberId);
  }

  private int outboxOf(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.outbox WHERE dedupe_key = ?", Integer.class, "sms:" + noticeId);
  }

  private int count(String table) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE room_record_id = ?", Integer.class, room);
  }

  private UUID insertRoom() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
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

  private UUID seat(PartySide side, UUID memberId, String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side.name(),
        memberId,
        status);
    return id;
  }

  private UUID part() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        id,
        room);
    return id;
  }
}
