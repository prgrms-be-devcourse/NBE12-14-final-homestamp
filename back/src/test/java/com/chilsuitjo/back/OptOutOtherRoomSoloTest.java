package com.chilsuitjo.back;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.auth.service.MemberPhoneHmacFill;
import com.chilsuitjo.back.link.rule.LinkToken;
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
 * 초대 번호가 <b>다른 호실</b> 링크에서 문자를 그만 받았을 때 이 호실의 초대한 쪽이 혼자 진행으로 넘어갈 수 없는 지금 동작을 재현한다(#717·#729 후속, 이슈
 * #754).
 *
 * <p>링크 그만 받기({@code links/stop})는 번호를 수신 거부 목록에 넣지만, 번호를 비우는 자리는 그 링크의 호실 자리뿐이다({@code
 * LinkStopStateStore.load}). 그래서 같은 번호로 초대된 다른 호실 자리는 번호가 남은 초대됨이다. 그 호실의 초대가 넣은 요청 통지 문자가 아직 나가지
 * 않았으면(밤 시간 미룸·다시 시도 대기 등) 작업자가 수신 거부로 보내지 않는다(dev는 줄만 끝냄, #729는 보내기 전 취소). 전달·열람이 없어 기다림이 시작되지
 * 않고(① 미확인 없음), 번호가 남아 ② 수신 거부가 아니며, 최종 실패가 아니라 ⑤ 문자가 가지 않음도 아니다. 요청은 기다림에 계속 남는다. 같은 번호로 다시 초대하면
 * {@code PHONE_OPTED_OUT}이라 초대 경로로 다시 알릴 길도 없다.
 *
 * <p><b>이 시험은 지금 동작을 고정한다.</b> 해결(이슈 #754 협의 뒤)에서는 그 호실 자리도 번호를 비워 ② 수신 거부로 혼자 잠글 수 있게 되므로, 그때 아래
 * 기대값을 바꾼다. 같은 호실 링크로 그만 받으면 바로 열리는 대조는 {@code InspectionLockAloneWaitingApiTest}에 있다.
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
    // 그 링크의 호실 자리만 비운다
    assertThat(invitePhone(seatA)).isNull();
    assertThat(invitePhone(seatB)).isNotNull();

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
    // 번호가 남은 초대됨이라 ② 수신 거부가 아니고, 최종 실패가 아니라 ⑤도 아니다
    detail(roomB, inspection).andExpect(jsonPath("$.availableActions", not(hasItem("lock-alone"))));
    lockAlone(roomB, inspection)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOLO_NOT_ALLOWED"));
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
                .content("{\"phone\":\"" + phone + "\",\"consentVersion\":\"v1\",\"record\":null}"))
        .andExpect(status().isOk());
  }

  /** 그 자리로 보낸 링크에서 문자를 그만 받는다. 토큰 원문은 저장되지 않아 같은 자리·번호의 링크를 하나 더 넣어 누른다. */
  private void stop(Room room, UUID seat, String phone) throws Exception {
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
        .andExpect(status().isNoContent());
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
