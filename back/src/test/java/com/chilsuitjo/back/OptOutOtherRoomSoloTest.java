package com.chilsuitjo.back;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.auth.service.MemberPhoneHmacFill;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.link.service.OptOutSeatWorker;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.notification.service.UnconfirmedWorker;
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
 * 초대 번호가 <b>다른 호실</b> 링크에서 문자를 그만 받았을 때 이 호실의 초대한 쪽도 ② 수신 거부로 혼자 진행할 수 있는지 본다(이슈 #754).
 *
 * <p>링크 그만 받기({@code links/stop})는 번호를 수신 거부 목록에 넣고, 링크 자리 번호를 비우기 전에 같은 번호로 초대된 다른 호실 자리를 찾아 자리마다
 * 아웃박스 줄({@code OPT_OUT_SEAT})을 남긴다. 커밋 뒤 {@code OptOutSeatWorker}가 호실마다 따로 그 자리 번호를 비우고 초대한 쪽에
 * 알린다. 비우기 전에는 이 호실 요청이 기다림에 머물고(통지 문자는 수신 거부로 나가지 않음), 비운 뒤에는 ② 수신 거부로 혼자 잠글 수 있다. 같은 호실 링크로 그만
 * 받으면 바로 열리는 대조는 {@code InspectionLockAloneWaitingApiTest}에 있다.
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
class OptOutOtherRoomSoloTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private MemberPhoneHmacFill memberHmacFill;
  @Autowired private OutboxWorker worker;
  @Autowired private FakeSmsGateway gateway;
  @Autowired private UnconfirmedWorker unconfirmedWorker;
  @Autowired private OptOutSeatWorker seatWorker;

  /** 그만 받기를 누르는 링크의 호실. */
  private Room roomA;

  /** 같은 번호로 초대한, 혼자 진행이 막히는 호실. */
  private Room roomB;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    gateway.reset();
    roomA = room();
    roomB = room();
  }

  @Test
  void 초대_문자가_나가기_전에_다른_호실_링크로_그만_받으면_이_호실은_번호가_남고_요청이_기다림에_머문다() throws Exception {
    String phone = newPhone();
    UUID seatA = emptySeat(roomA);
    invite(roomA, phone);
    // 호실 B: 확인 요청 중인 점검이 있는 채로 초대한다. 초대가 요청을 열고 그 통지를 문자로 넣는다(InviteRequestLinker)
    UUID seatB = emptySeat(roomB);
    UUID inspection = requestedWith(roomB);
    invite(roomB, phone);
    UUID request = myRequest(inspection);
    assertThat(requestSmsLineStatuses(request)).containsOnly("PENDING");

    // 문자가 나가기 전(밤 시간 미룸·다시 시도 대기 등)에 호실 A 링크로 그만 받는다
    stop(roomA, seatA, phone);
    // 그 링크의 호실 자리는 바로 비우고, 다른 호실 자리는 줄만 남긴다(커밋 뒤 작업자 몫)
    assertThat(invitePhone(seatA)).isNull();
    assertThat(invitePhone(seatB)).isNotNull();
    assertThat(seatJobStatuses(seatB)).containsExactly("PENDING");

    drainOutbox();

    // 이 요청의 문자는 업체에 가지 않고(수신 거부, 03 K), 작업자가 가져가 끝냈다(대기에 남은 것이 아님)
    assertThat(gateway.sentBatchIds()).doesNotContainAnyElementsOf(requestSmsNotices(request));
    assertThat(requestSmsLineStatuses(request)).isNotEmpty().doesNotContain("PENDING", "SENDING");
    assertThat(deliveredRequestSms(request)).isZero();
    // 기다림이 시작되지 않아 미확인 작업자가 돌아도 그대로다(① 없음)
    unconfirmedWorker.runOnce(50);
    assertThat(requestValue(request, "status")).isEqualTo("WAITING");
    assertThat(requestValue(request, "first_notified_at")).isNull();
    assertThat(requestValue(request, "unconfirmed_due_at")).isNull();
    // 작업자가 돌기 전에는 번호가 남은 초대됨이라 ② 수신 거부가 아니다
    detail(roomB, inspection).andExpect(jsonPath("$.availableActions", not(hasItem("lock-alone"))));

    seatWorker.runOnce();

    // 호실 B 자리도 번호를 비우고, 초대한 쪽에 한 번 알린다. 다시 돌려도 알림은 늘지 않는다
    assertThat(invitePhone(seatB)).isNull();
    assertThat(seatJobStatuses(seatB)).containsExactly("DONE");
    assertThat(optedOutNotices(roomB)).isEqualTo(1);
    seatWorker.runOnce();
    assertThat(optedOutNotices(roomB)).isEqualTo(1);
    // ② 수신 거부로 혼자 잠글 수 있다
    detail(roomB, inspection).andExpect(jsonPath("$.availableActions", hasItem("lock-alone")));
    lockAlone(roomB, inspection).andExpect(status().isOk());
  }

  @Test
  void 작업자가_돌기_전에_번호를_고쳤거나_거부가_풀렸으면_자리를_비우지_않는다() throws Exception {
    String phone = newPhone();
    UUID seatA = emptySeat(roomA);
    invite(roomA, phone);
    UUID seatB = emptySeat(roomB);
    invite(roomB, phone);
    Room roomC = room();
    UUID seatC = emptySeat(roomC);
    invite(roomC, phone);

    stop(roomA, seatA, phone);
    assertThat(seatJobStatuses(seatB)).containsExactly("PENDING");
    assertThat(seatJobStatuses(seatC)).containsExactly("PENDING");
    // 호실 B는 그사이 번호를 고쳐 다시 초대했다(수신 거부 번호로는 초대할 수 없어 다른 번호)
    String other = newPhone();
    jdbc.update("UPDATE state.party SET invite_phone = ? WHERE id = ?", other, seatB);

    seatWorker.runOnce();

    assertThat(invitePhone(seatB)).isEqualTo(other);
    assertThat(optedOutNotices(roomB)).isZero();
    assertThat(invitePhone(seatC)).isNull();
    assertThat(optedOutNotices(roomC)).isEqualTo(1);

    // 거부가 풀린 뒤(번호 주인 가입·인증) 남은 옛 줄은 같은 번호의 자리를 비우지 않는다
    String phone2 = newPhone();
    Room roomD = room();
    UUID seatD = emptySeat(roomD);
    invite(roomD, phone2);
    Room roomE = room();
    UUID seatE = emptySeat(roomE);
    invite(roomE, phone2);
    stop(roomD, seatD, phone2);
    jdbc.update("DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", phoneHmacs.phoneHmac(phone2));

    seatWorker.runOnce();

    assertThat(invitePhone(seatE)).isNotNull();
    assertThat(seatJobStatuses(seatE)).containsExactly("DONE");
    assertThat(optedOutNotices(roomE)).isZero();
  }

  @Test
  void 거절된_자리는_번호만_비우고_알리지_않는다() throws Exception {
    String phone = newPhone();
    UUID seatA = emptySeat(roomA);
    invite(roomA, phone);
    UUID seatB = emptySeat(roomB);
    invite(roomB, phone);
    jdbc.update("UPDATE state.party SET status = 'REJECTED' WHERE id = ?", seatB);

    stop(roomA, seatA, phone);
    seatWorker.runOnce();

    assertThat(invitePhone(seatB)).isNull();
    assertThat(seatJobStatuses(seatB)).containsExactly("DONE");
    assertThat(optedOutNotices(roomB)).isZero();
  }

  @Test
  void 알림_저장이_실패하면_비우기도_되돌리고_그_줄만_미뤘다가_다시_끝낸다() throws Exception {
    String phone = newPhone();
    UUID seatA = emptySeat(roomA);
    invite(roomA, phone);
    UUID seatB = emptySeat(roomB);
    invite(roomB, phone);
    Room roomC = room();
    UUID seatC = emptySeat(roomC);
    invite(roomC, phone);
    stop(roomA, seatA, phone);
    // 모양이 틀린 줄은 다시 해도 같으므로 실패로 둔다
    jdbc.update(
        """
        INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at,
          created_at, version)
        VALUES (?, 'OPT_OUT_SEAT', ?, '{"linkId":"not-a-uuid"}', 'PENDING', 0, now(), now(), 0)
        """,
        UUID.randomUUID(),
        "opt-out-seat:test:" + UUID.randomUUID());
    // 호실 B 알림 저장만 실패한다
    OptOutSeatWorker.Result first;
    failNotificationsOf(roomB);
    try {
      first = seatWorker.runOnce();
    } finally {
      dropNotificationFailure();
    }

    assertThat(first.retried()).isEqualTo(1);
    // 실패한 호실 B는 비우기도 되돌아가고 줄은 대기(시도 1, 다음 시각 미룸), 호실 C는 끝났다
    assertThat(invitePhone(seatB)).isNotNull();
    assertThat(seatJobStatuses(seatB)).containsExactly("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT attempts FROM state.outbox WHERE kind = 'OPT_OUT_SEAT'"
                    + " AND payload ->> 'partyId' = ? AND next_attempt_at > now()",
                Integer.class,
                seatB.toString()))
        .isEqualTo(1);
    assertThat(optedOutNotices(roomB)).isZero();
    assertThat(invitePhone(seatC)).isNull();
    assertThat(optedOutNotices(roomC)).isEqualTo(1);
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM state.outbox WHERE kind = 'OPT_OUT_SEAT'"
                    + " AND payload ->> 'linkId' = 'not-a-uuid'",
                String.class))
        .containsExactly("FAILED");

    // 다음 시각이 되면 다시 꺼내 끝낸다
    jdbc.update(
        "UPDATE state.outbox SET next_attempt_at = now() WHERE kind = 'OPT_OUT_SEAT'"
            + " AND payload ->> 'partyId' = ?",
        seatB.toString());
    seatWorker.runOnce();

    assertThat(invitePhone(seatB)).isNull();
    assertThat(seatJobStatuses(seatB)).containsExactly("DONE");
    assertThat(optedOutNotices(roomB)).isEqualTo(1);
  }

  @Test
  void 그만_받기가_되돌아가면_다른_호실_줄도_남지_않는다() throws Exception {
    String phone = newPhone();
    UUID seatA = emptySeat(roomA);
    invite(roomA, phone);
    UUID seatB = emptySeat(roomB);
    invite(roomB, phone);
    // 링크 자리 알림 저장이 실패하면 그만 받기 트랜잭션 전체가 되돌아간다(500)
    failNotificationsOf(roomA);
    try {
      stopExpecting(roomA, seatA, phone, status().isInternalServerError());
    } finally {
      dropNotificationFailure();
    }

    assertThat(invitePhone(seatA)).isNotNull();
    assertThat(seatJobStatuses(seatB)).isEmpty();
  }

  // ---- 준비물 ----

  private record Room(UUID id, UUID tenant, UUID part) {}

  private Room room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', DATE '2026-03-01', 'LIVING', 'TENANT',
                CURRENT_TIMESTAMP, 0)
        """,
        id);
    UUID tenant = member(newPhone());
    seat(id, "TENANT", tenant, "CONNECTED");
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, (SELECT id FROM state.part_template ORDER BY sort_order LIMIT 1), '안방', '천장', 0,
               CURRENT_TIMESTAMP, 0
        """,
        part,
        id);
    return new Room(id, tenant, part);
  }

  /** 빈 집주인 자리. */
  private UUID emptySeat(Room room) {
    return seat(room.id(), "LANDLORD", null, "EMPTY");
  }

  /** 빈 집주인 자리를 실제 초대 API로 초대한다(호실 초대). */
  private void invite(Room room, String phone) throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/invite", room.id())
                .with(loginAs(room.tenant()))
                .header("Idempotency-Key", "invite-" + room.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"phone\":\""
                        + phone
                        + "\",\"consentVersion\":\""
                        + CURRENT
                        + "\",\"record\":null}"))
        .andExpect(status().isOk());
  }

  /** 그 자리로 보낸 링크에서 문자를 그만 받는다. 토큰 원문은 저장되지 않아 같은 자리·번호의 링크를 하나 더 넣어 누른다. */
  private void stop(Room room, UUID seat, String phone) throws Exception {
    stopExpecting(room, seat, phone, status().isNoContent());
  }

  private void stopExpecting(
      Room room,
      UUID seat,
      String phone,
      org.springframework.test.web.servlet.ResultMatcher expected)
      throws Exception {
    // 번호 잠금 회원 확인은 HMAC을 채우지 않은 회원이 하나라도 있으면 실패한다(#462)
    memberHmacFill.fillAll();
    String token = LinkToken.newToken();
    jdbc.update(
        """
        INSERT INTO state.link (id, room_record_id, party_id, issued_by_member_id, kind, token_hash,
          phone_hmac, created_at, version)
        VALUES (?, ?, ?, ?, 'INVITE', ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room.id(),
        seat,
        room.tenant(),
        LinkToken.hash(token),
        phoneHmacs.phoneHmac(phone));
    mvc.perform(
            post("/api/public/links/stop")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"))
        .andExpect(expected);
  }

  /** 넣어 둔 문자를 작업자가 모두 처리할 때까지 돌린다(다른 시험이 남긴 줄도 함께 처리될 수 있음). */
  private void drainOutbox() {
    for (int i = 0; i < 20 && worker.runOnce() > 0; i++) {
      // 다음 묶음
    }
  }

  private UUID requestedWith(Room room) throws Exception {
    UUID inspection =
        created(
            mvc.perform(
                post("/api/rooms/{id}/inspections", room.id())
                    .with(loginAs(room.tenant()))
                    .header("Idempotency-Key", "start-" + room.id())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_IN\"}")));
    created(
        mvc.perform(
            post("/api/inspections/{id}/items", inspection)
                .with(loginAs(room.tenant()))
                .header("Idempotency-Key", "item-" + room.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + room.part()
                        + "\",\"description\":\"벽지 찢어짐\",\"uploadTickets\":[]}")));
    mvc.perform(
            post("/api/inspections/{id}/request-confirm", inspection)
                .with(loginAs(room.tenant()))
                .header("Idempotency-Key", "request-" + room.id()))
        .andExpect(status().isOk());
    return inspection;
  }

  private UUID myRequest(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT id FROM state.response_request WHERE inspection_id = ? AND requested_by_side ="
            + " 'TENANT'",
        UUID.class,
        inspection);
  }

  private int deliveredRequestSms(UUID request) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.notice WHERE response_request_id = ? AND channel = 'SMS'"
            + " AND (sent_at IS NOT NULL OR delivered_at IS NOT NULL)",
        Integer.class,
        request);
  }

  private List<UUID> requestSmsNotices(UUID request) {
    return jdbc.queryForList(
        "SELECT id FROM state.notice WHERE response_request_id = ? AND channel = 'SMS'",
        UUID.class,
        request);
  }

  private List<String> requestSmsLineStatuses(UUID request) {
    return jdbc.queryForList(
        """
        SELECT o.status FROM state.outbox o JOIN state.notice n ON n.id::text = o.payload->>'noticeId'
        WHERE n.response_request_id = ? AND n.channel = 'SMS'
        """,
        String.class,
        request);
  }

  /** 그 호실의 서비스 안 알림 저장을 실패하게 한다(시험 DB 트리거, 끝나면 {@link #dropNotificationFailure}). */
  private void failNotificationsOf(Room room) {
    jdbc.execute(
        """
        CREATE OR REPLACE FUNCTION state.test_fail_notification() RETURNS trigger
            LANGUAGE plpgsql AS $$
        BEGIN
          IF NEW.room_record_id = '%s'::uuid THEN
            RAISE EXCEPTION 'test notification failure';
          END IF;
          RETURN NEW;
        END;
        $$
        """
            .formatted(room.id()));
    jdbc.execute(
        "CREATE TRIGGER trg_test_fail_notification BEFORE INSERT ON state.in_app_notification"
            + " FOR EACH ROW EXECUTE FUNCTION state.test_fail_notification()");
  }

  private void dropNotificationFailure() {
    jdbc.execute("DROP TRIGGER IF EXISTS trg_test_fail_notification ON state.in_app_notification");
    jdbc.execute("DROP FUNCTION IF EXISTS state.test_fail_notification()");
  }

  private List<String> seatJobStatuses(UUID seat) {
    return jdbc.queryForList(
        "SELECT status FROM state.outbox WHERE kind = 'OPT_OUT_SEAT' AND payload ->> 'partyId' = ?",
        String.class,
        seat.toString());
  }

  private int optedOutNotices(Room room) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.in_app_notification WHERE room_record_id = ? AND member_id = ?"
            + " AND topic = 'COUNTERPART_OPTED_OUT'",
        Integer.class,
        room.id(),
        room.tenant());
  }

  private Object requestValue(UUID request, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM state.response_request WHERE id = ?", Object.class, request);
  }

  private ResultActions lockAlone(Room room, UUID inspection) throws Exception {
    return mvc.perform(
        post("/api/inspections/{id}/lock-alone", inspection)
            .with(loginAs(room.tenant()))
            .header("Idempotency-Key", "solo-" + room.id()));
  }

  private ResultActions detail(Room room, UUID inspection) throws Exception {
    return mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(room.tenant())));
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

  private UUID seat(UUID room, String side, UUID memberId, String status) {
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
