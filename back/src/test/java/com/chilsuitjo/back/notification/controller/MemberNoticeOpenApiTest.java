package com.chilsuitjo.back.notification.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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

/**
 * 회원 문자 링크 열기({@code POST /api/me/notices/{id}/open}, 06 NOTI-3c, #533)를 실제 API·DB로 본다. 받는 자리의 지금
 * 회원만 열고, 처음 열 때만 열람이 되어 기다림이 시작되며, 문자 설정은 바뀌지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MemberNoticeOpenApiTest {

  private static final String REGION = "9999999995";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private final Instant sentAt = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(600);
  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID landlordParty;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES (?, '테스트', '회원링크동') ON CONFLICT DO NOTHING",
        REGION);
    room = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at,"
            + " version) VALUES (?, ?, '회원 링크 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)",
        room,
        REGION);
    tenant = member();
    landlord = member();
    seat("TENANT", tenant);
    landlordParty = seat("LANDLORD", landlord);
  }

  /** 모은 문자(NOTI-1)의 이끈 통지를 열면 연 통지만 열람이고, 그 문자에 담긴 열린 요청을 대상과 함께 돌려준다(A #678 7298780547). */
  @Test
  void 모은_문자의_링크를_열면_연_통지만_열람이고_열린_요청을_대상과_함께_돌려준다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "SENT", null);
    UUID b = request("WAITING", "CLOSE_CONFIRM");
    UUID other = smsNotice(b, landlordParty, "SENT", null);
    UUID answered = request("ANSWERED", "AMOUNT_CONFIRM");
    UUID done = smsNotice(answered, landlordParty, "SENT", null);
    batch(lead, other, done);

    open(lead, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.target.kind").value("ROOM_RECORD"))
        .andExpect(jsonPath("$.batch.length()").value(2))
        .andExpect(jsonPath("$.batch[?(@.requestId == '" + a + "')]").exists())
        .andExpect(
            jsonPath("$.batch[?(@.requestId == '" + b + "')].target.kind").value("ROOM_RECORD"))
        .andExpect(jsonPath("$.batch[?(@.requestId == '" + answered + "')]").doesNotExist());

    // 그리기 전에는 연 통지만 열람(보여 주지 않은 요청의 기다림을 시작하지 않음)
    assertThat(notice(lead).get("status")).isEqualTo("VIEWED");
    assertThat(notice(other).get("status")).isEqualTo("SENT");
    assertThat(waitStartedAt(b)).isNull();
  }

  @Test
  void 이끈_요청이_닫히면_남은_한_건만_돌려주고_모두_닫히면_빈_목록이다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "SENT", null);
    UUID b = request("WAITING", "CLOSE_CONFIRM");
    UUID other = smsNotice(b, landlordParty, "SENT", null);
    batch(lead, other);
    jdbc.update("UPDATE state.response_request SET status = 'ANSWERED' WHERE id = ?", a);

    open(lead, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.batch.length()").value(1))
        .andExpect(jsonPath("$.batch[0].requestId").value(b.toString()))
        .andExpect(jsonPath("$.batch[0].target.kind").value("ROOM_RECORD"));

    jdbc.update("UPDATE state.response_request SET status = 'ANSWERED' WHERE id = ?", b);
    open(lead, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.batch.length()").value(0));
  }

  @Test
  void 혼자_나간_문자는_batch가_null이다() throws Exception {
    UUID notice = smsNotice(request("WAITING"), landlordParty, "SENT", null);

    open(notice, landlord).andExpect(status().isOk()).andExpect(jsonPath("$.batch").isEmpty());
  }

  /**
   * A 시험 1: 모은 문자(요청 a + 재통지 b) → open은 a만, 목록을 그린 뒤 shown은 a·b 문자 통지 모두 열람이고 보낸 쪽 한 줄이 둘 다 "열어
   * 봤어요".
   */
  @Test
  void 목록을_그린_뒤_shown하면_그_문자의_통지가_모두_열람이고_보낸_쪽_한_줄이_열어_봤어요다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "SENT", null);
    UUID b = request("WAITING", "CLOSE_CONFIRM");
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = ?, renotify_due_at = ? WHERE id = ?",
        Timestamp.from(sentAt.minusSeconds(3 * 86400)),
        Timestamp.from(sentAt.minusSeconds(60)),
        b);
    UUID renotice = smsNotice(b, landlordParty, "DELIVERED", null);
    jdbc.update("UPDATE state.notice SET kind = 'RENOTIFY' WHERE id = ?", renotice);
    batch(lead, renotice);

    open(lead, landlord).andExpect(status().isOk());
    assertThat(notice(renotice).get("status")).isEqualTo("DELIVERED");

    shown(landlord, lead, a, b).andExpect(status().isOk()).andExpect(jsonPath("$.viewed").value(1));

    assertThat(notice(lead).get("status")).isEqualTo("VIEWED");
    assertThat(notice(renotice).get("status")).isEqualTo("VIEWED");
    assertThat(
            jdbc.queryForObject(
                "SELECT unconfirmed_due_at FROM state.response_request WHERE id = ?",
                Timestamp.class,
                b))
        .isNotNull();
    mvc.perform(get("/api/rooms/{id}/sent-requests", room).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[?(@.requestId == '" + a + "')].line").value("VIEWED"))
        .andExpect(jsonPath("$[?(@.requestId == '" + b + "')].line").value("VIEWED"));
  }

  /** A 시험 3: 화면이 그린 요청만 열람이다(같은 묶음의 c는 그대로). */
  @Test
  void shown은_requestIds_밖으로_넓히지_않는다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "SENT", null);
    UUID b = request("WAITING", "CLOSE_CONFIRM");
    UUID nb = smsNotice(b, landlordParty, "SENT", null);
    UUID c = request("WAITING", "AMOUNT_CONFIRM");
    UUID nc = smsNotice(c, landlordParty, "SENT", null);
    batch(lead, nb, nc);

    shown(landlord, lead, b).andExpect(status().isOk());

    assertThat(notice(nb).get("status")).isEqualTo("VIEWED");
    assertThat(notice(nc).get("status")).isEqualTo("SENT");
    assertThat(notice(lead).get("status")).isEqualTo("SENT");
    assertThat(waitStartedAt(c)).isNull();
  }

  /** A 시험 4: 남의 통지·다른 호실·묶음 없는 연 통지는 NOT_FOUND이고 아무것도 바뀌지 않는다. */
  @Test
  void 연_통지가_내_회원_문자가_아니면_NOT_FOUND이고_아무것도_적지_않는다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "SENT", null);
    UUID inApp = inAppNotice(a, landlordParty);

    // 받는 사람이 아님
    shown(tenant, lead, a).andExpect(status().isNotFound());
    // 없는 통지
    shown(landlord, UUID.randomUUID(), a).andExpect(status().isNotFound());
    // 묶음 ID 없음(아직 안 보낸 문자)
    UUID queued = smsNotice(request("WAITING", "CLOSE_CONFIRM"), landlordParty, "REQUESTED", null);
    shown(landlord, queued, a).andExpect(status().isNotFound());
    // 다른 호실 경로
    mvc.perform(
            post("/api/rooms/{id}/requests/shown", UUID.randomUUID())
                .with(loginAs(landlord))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"requestIds\":[\"" + a + "\"]}"))
        .andExpect(status().isNotFound());

    assertThat(notice(lead).get("status")).isEqualTo("SENT");
    assertThat(notice(inApp).get("status")).isEqualTo("REQUESTED");
    assertThat(waitStartedAt(a)).isNull();
  }

  @Test
  void requestIds가_100개를_넘으면_400이고_아무것도_적지_않는다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID inApp = inAppNotice(a, landlordParty);
    UUID[] ids = new UUID[101];
    ids[0] = a;
    for (int i = 1; i < ids.length; i++) {
      ids[i] = UUID.randomUUID();
    }

    shown(landlord, null, ids).andExpect(status().isBadRequest());
    assertThat(notice(inApp).get("status")).isEqualTo("REQUESTED");
  }

  /** 연결·다시 공유 목록: 연 통지 없이 그 요청의 안 연 서비스 안 알림을 종류와 상관없이 모두 열고, 다시 불러도 기다림을 바꾸지 않는다. */
  @Test
  void 연_통지_없이_부르면_그_요청의_서비스_안_알림을_모두_열고_다시_불러도_같다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID first = inAppNotice(a, landlordParty);
    UUID again = inAppNotice(a, landlordParty);
    jdbc.update("UPDATE state.notice SET kind = 'RENOTIFY' WHERE id = ?", again);
    UUID mine = request("WAITING", "CLOSE_CONFIRM");
    jdbc.update(
        "UPDATE state.response_request SET requested_by_side = 'LANDLORD' WHERE id = ?", mine);

    shown(landlord, null, a, mine)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.viewed").value(2));

    assertThat(notice(first).get("status")).isEqualTo("VIEWED");
    assertThat(notice(again).get("status")).isEqualTo("VIEWED");
    Timestamp started = waitStartedAt(a);
    assertThat(started).isNotNull();
    // 내가 보낸 요청은 대상이 아니다
    assertThat(waitStartedAt(mine)).isNull();

    shown(landlord, null, a).andExpect(status().isOk()).andExpect(jsonPath("$.viewed").value(0));
    assertThat(waitStartedAt(a)).isEqualTo(started);
  }

  /** D 7299461967 2번: 연 통지 없이 부르면(일반 목록) 서비스 안 알림만 열람이고, 이미 보낸 문자 통지는 증거가 없어 그대로다. */
  @Test
  void 연_통지_없이_부르면_보낸_문자_통지는_그대로이고_서비스_안_알림만_열람이다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID sms = smsNotice(a, landlordParty, "SENT", null);
    UUID inApp = inAppNotice(a, landlordParty);

    shown(landlord, null, a).andExpect(status().isOk()).andExpect(jsonPath("$.viewed").value(1));

    assertThat(notice(inApp).get("status")).isEqualTo("VIEWED");
    assertThat(notice(sms).get("status")).isEqualTo("SENT");
    assertThat(notice(sms).get("viewed_at")).isNull();
  }

  /** D 7299461967 2번: 연 통지가 있어도 같은 요청을 다시 보낸 문자(다른 묶음)는 그 링크의 증거가 아니라 그대로다. */
  @Test
  void 연_통지가_있어도_다른_묶음으로_다시_보낸_문자_통지는_그대로다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "FAILED", null);
    UUID b = request("WAITING", "CLOSE_CONFIRM");
    UUID nb = smsNotice(b, landlordParty, "SENT", null);
    UUID resent = smsNotice(a, landlordParty, "SENT", null);
    jdbc.update("UPDATE state.notice SET resend_of_notice_id = ? WHERE id = ?", lead, resent);
    // 처음 묶음(lead·nb)은 실패한 lead 대신 nb가 이끈다. 다시 보낸 문자는 자기 묶음이다
    jdbc.update("UPDATE state.notice SET batch_lead_id = ? WHERE id IN (?, ?)", nb, lead, nb);

    shown(landlord, nb, a, b).andExpect(status().isOk());

    assertThat(notice(nb).get("status")).isEqualTo("VIEWED");
    assertThat(notice(resent).get("status")).isEqualTo("SENT");
    assertThat(notice(lead).get("status")).isEqualTo("FAILED");
  }

  /**
   * 같은 링크를 거의 동시에 두 번 열어도(화면의 두 번 실행·연타) 둘 다 200이고 열람은 한 번이다. 잠그기 전에 읽어 둔 통지를 잠근 뒤 다시 읽지 않으면 뒤 요청이
   * 앞 열람의 version으로 저장하다 409가 났다(#678 브라우저 확인). 목록 뒤 shown도 같다.
   */
  @Test
  void 같은_링크를_동시에_열거나_shown해도_둘_다_200이고_열람은_한_번이다() throws Exception {
    UUID a = request("WAITING", "CORRECTION_CONFIRM");
    UUID lead = smsNotice(a, landlordParty, "SENT", null);
    UUID b = request("WAITING", "CLOSE_CONFIRM");
    UUID nb = smsNotice(b, landlordParty, "SENT", null);
    batch(lead, nb);

    for (int round = 0; round < 5; round++) {
      List<Integer> opened = twice(() -> open(lead, landlord));
      assertThat(opened).containsOnly(200);
      List<Integer> shownTwice = twice(() -> shown(landlord, lead, a, b));
      assertThat(shownTwice).containsOnly(200);
    }
    assertThat(notice(lead).get("status")).isEqualTo("VIEWED");
    assertThat(notice(nb).get("status")).isEqualTo("VIEWED");
  }

  private List<Integer> twice(java.util.concurrent.Callable<ResultActions> call) throws Exception {
    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.Callable<Integer> task =
          () -> {
            go.await();
            return call.call().andReturn().getResponse().getStatus();
          };
      var first = pool.submit(task);
      var second = pool.submit(task);
      go.countDown();
      return List.of(first.get(), second.get());
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void 모은_문자의_다른_통지_ID로_열면_그_통지만_열람이다() throws Exception {
    UUID lead = smsNotice(request("WAITING", "CORRECTION_CONFIRM"), landlordParty, "SENT", null);
    UUID other = smsNotice(request("WAITING", "CLOSE_CONFIRM"), landlordParty, "SENT", null);
    jdbc.update("UPDATE state.notice SET batch_lead_id = ? WHERE id = ?", lead, other);

    open(other, landlord).andExpect(status().isOk());

    assertThat(notice(other).get("status")).isEqualTo("VIEWED");
    assertThat(notice(lead).get("status")).isEqualTo("SENT");
  }

  @Test
  void 받는_회원이_처음_열면_열어_봤어요가_되고_기다림이_시작되며_다시_열어도_같다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);

    open(notice, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.target.kind").value("ROOM_RECORD"))
        .andExpect(jsonPath("$.target.id").value(room.toString()));

    Map<String, Object> first = notice(notice);
    assertThat(first.get("status")).isEqualTo("VIEWED");
    assertThat(first.get("viewed_at")).isNotNull();
    Timestamp started = waitStartedAt(request);
    assertThat(started).isNotNull();

    // 다시 열면 시각·응답이 그대로다
    open(notice, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()));
    assertThat(notice(notice).get("viewed_at")).isEqualTo(first.get("viewed_at"));
    assertThat(waitStartedAt(request)).isEqualTo(started);
    // 여는 것으로 문자 설정을 바꾸지 않는다(NOTI-8b)
    assertThat(
            jdbc.queryForObject(
                "SELECT sms_enabled FROM state.member WHERE id = ?", Boolean.class, landlord))
        .isTrue();
  }

  @Test
  void 받는_사람이_아니거나_없는_통지거나_회원_문자가_아니면_NOT_FOUND이고_아무것도_바꾸지_않는다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);

    open(notice, tenant).andExpect(status().isNotFound());
    open(notice, member()).andExpect(status().isNotFound());
    open(UUID.randomUUID(), landlord).andExpect(status().isNotFound());
    assertThat(notice(notice).get("status")).isEqualTo("SENT");

    // 서비스 안 알림 통지, 보내기 전 취소한 문자
    UUID inApp = inAppNotice(request, landlordParty);
    open(inApp, landlord).andExpect(status().isNotFound());
    UUID cancelled = smsNotice(request, landlordParty, "CANCELLED", null);
    open(cancelled, landlord).andExpect(status().isNotFound());
    assertThat(waitStartedAt(request)).isNull();
  }

  @Test
  void 받는_자리를_떠났으면_NOT_FOUND다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);
    jdbc.update(
        "UPDATE state.party SET status = 'EMPTY', member_id = NULL, connected_at = NULL WHERE id = ?",
        landlordParty);

    open(notice, landlord).andExpect(status().isNotFound());
  }

  @Test
  void 답한_요청이면_열람을_적지_않고_상세를_알려_준다() throws Exception {
    UUID request = request("ANSWERED");
    UUID notice = smsNotice(request, landlordParty, "SENT", null);

    open(notice, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()));

    assertThat(notice(notice).get("status")).isEqualTo("SENT");
    assertThat(notice(notice).get("viewed_at")).isNull();
  }

  @Test
  void 최종_실패한_문자는_늦게_열어도_열람으로_바꾸지_않는다() throws Exception {
    UUID request = request("WAITING");
    UUID notice = smsNotice(request, landlordParty, "FAILED", null);

    open(notice, landlord).andExpect(status().isOk());

    assertThat(notice(notice).get("status")).isEqualTo("FAILED");
    assertThat(waitStartedAt(request)).isNull();
  }

  @Test
  void 재통지_문자를_열면_미확인_기한을_적는다() throws Exception {
    UUID request = request("WAITING");
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = ?, renotify_due_at = ? WHERE id = ?",
        Timestamp.from(sentAt.minusSeconds(3 * 86400)),
        Timestamp.from(sentAt.minusSeconds(60)),
        request);
    UUID renotice = smsNotice(request, landlordParty, "SENT", null);
    jdbc.update("UPDATE state.notice SET kind = 'RENOTIFY' WHERE id = ?", renotice);

    open(renotice, landlord).andExpect(status().isOk());

    assertThat(notice(renotice).get("status")).isEqualTo("VIEWED");
    assertThat(
            jdbc.queryForObject(
                "SELECT unconfirmed_due_at FROM state.response_request WHERE id = ?",
                Timestamp.class,
                request))
        .isNotNull();
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    UUID notice = smsNotice(request("WAITING"), landlordParty, "SENT", null);

    mvc.perform(post("/api/me/notices/{id}/open", notice)).andExpect(status().isUnauthorized());
    assertThat(notice(notice).get("status")).isEqualTo("SENT");
  }

  // ---- 준비물 ----

  private void batch(UUID lead, UUID... members) {
    for (UUID m : members) {
      jdbc.update("UPDATE state.notice SET batch_lead_id = ? WHERE id = ?", lead, m);
    }
  }

  private ResultActions shown(UUID who, UUID opened, UUID... requestIds) throws Exception {
    StringBuilder ids = new StringBuilder();
    for (UUID id : requestIds) {
      ids.append(ids.isEmpty() ? "" : ",").append('"').append(id).append('"');
    }
    String body =
        "{\"requestIds\":["
            + ids
            + "]"
            + (opened == null ? "" : ",\"openedNoticeId\":\"" + opened + "\"")
            + "}";
    return mvc.perform(
        post("/api/rooms/{id}/requests/shown", room)
            .with(loginAs(who))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions open(UUID notice, UUID who) throws Exception {
    return mvc.perform(post("/api/me/notices/{id}/open", notice).with(loginAs(who)));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', true, CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID seat(String side, UUID memberId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId);
    return id;
  }

  private UUID request(String status) {
    return request(status, "CORRECTION_CONFIRM");
  }

  /** 대상 없는 종류의 요청. 같은 종류의 기다림은 호실마다 하나다(ux_response_request_waiting). */
  private UUID request(String status, String kind) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.response_request (id, room_record_id, kind, requested_by_side, status,
          created_at, version)
        VALUES (?, ?, ?, 'TENANT', ?, ?, 0)
        """,
        id,
        room,
        kind,
        status,
        Timestamp.from(sentAt.minusSeconds(60)));
    return id;
  }

  private UUID smsNotice(UUID request, UUID party, String status, UUID linkId) {
    UUID id = UUID.randomUUID();
    boolean sent = !status.equals("CANCELLED") && !status.equals("REQUESTED");
    jdbc.update(
        """
        INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,
          kind, channel, status, link_id, sent_at, failed_at, provider_message_id,
          batch_lead_id, delivery_check_due_at, created_at, version)
        VALUES (?, ?, ?, ?, 'REQUEST', 'SMS', ?, ?, ?, ?, ?, ?, ?, ?, 0)
        """,
        id,
        room,
        request,
        party,
        status,
        linkId,
        sent ? Timestamp.from(sentAt) : null,
        status.equals("FAILED") ? Timestamp.from(sentAt.plusSeconds(60)) : null,
        sent ? "fake-" + id : null,
        sent ? id : null,
        sent && !status.equals("FAILED") ? Timestamp.from(sentAt.plusSeconds(3 * 86400)) : null,
        Timestamp.from(sentAt.minusSeconds(1)));
    return id;
  }

  private UUID inAppNotice(UUID request, UUID party) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,
          kind, channel, status, created_at, version)
        VALUES (?, ?, ?, ?, 'REQUEST', 'IN_APP', 'REQUESTED', ?, 0)
        """,
        id,
        room,
        request,
        party,
        Timestamp.from(sentAt));
    return id;
  }

  private Map<String, Object> notice(UUID id) {
    return jdbc.queryForMap("SELECT status, viewed_at FROM state.notice WHERE id = ?", id);
  }

  private Timestamp waitStartedAt(UUID request) {
    return jdbc.queryForObject(
        "SELECT first_notified_at FROM state.response_request WHERE id = ?",
        Timestamp.class,
        request);
  }
}
