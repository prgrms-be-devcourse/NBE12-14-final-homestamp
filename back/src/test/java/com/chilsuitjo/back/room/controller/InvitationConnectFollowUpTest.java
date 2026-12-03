package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.LinkInvalidReason;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.notification.service.ConnectionFollowUp;
import com.chilsuitjo.back.notification.service.InviteLinks;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 연결({@code POST /api/invitations/{partyId}/connect}, 06 ROOM-5a)이 연결 후속 포트 {@code
 * ConnectionFollowUp}을 부르는 자리(#532 (가), #614). 포트는 가짜로 바꿔 부른 순서·되돌림·멱등만 본다. 실제 포트가 남기는 알림은 {@code
 * InvitationAnswerApiTest}와 D {@code ConnectionFollowUpTest}가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InvitationConnectFollowUpTest {

  /** {@code InvitationApiTest}와 같은 법정동(시·도 97). */
  private static final String REGION = "9799999901";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @MockitoBean private ConnectionFollowUp followUp;
  @MockitoSpyBean private InviteLinks inviteLinks;

  private String phone;
  private UUID me;
  private UUID inviter;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '초대동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    phone = newPhone();
    me = member(phone);
    inviter = member(newPhone());
  }

  @Test
  void 자리_호실_링크를_처리한_뒤_같은_트랜잭션에서_포트를_한_번_부른다() throws Exception {
    UUID room = room();
    UUID seat = invitedSeat(room);
    inviteLink(room, seat);
    AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
    doAnswer(
            invocation -> {
              // 포트가 불린 때의 상태: 자리는 flush된 연결됨, 호실에는 처음 연결 시각, 트랜잭션 안
              seen.set(
                  Map.of(
                      "partyStatus",
                      jdbc.queryForObject(
                          "SELECT status FROM state.party WHERE id = ?", String.class, seat),
                      "roomConnected",
                      jdbc.queryForObject(
                              "SELECT counterpart_first_connected_at FROM state.room_record"
                                  + " WHERE id = ?",
                              Object.class,
                              room)
                          != null,
                      "inTransaction",
                      TransactionSynchronizationManager.isActualTransactionActive()));
              return true;
            })
        .when(followUp)
        .onConnected(any(), any());

    connect(seat, key()).andExpect(status().isOk());

    InOrder order = inOrder(inviteLinks, followUp);
    order.verify(inviteLinks).invalidateInvites(room, seat, LinkInvalidReason.CONNECTED);
    order.verify(followUp).onConnected(room, seat);
    verify(followUp, times(1)).onConnected(any(), any());
    assertThat(seen.get())
        .containsEntry("partyStatus", "CONNECTED")
        .containsEntry("roomConnected", true)
        .containsEntry("inTransaction", true);
  }

  @Test
  void 포트가_던지면_행동_자리_호실_링크가_함께_되돌아간다() throws Exception {
    UUID room = room();
    UUID seat = invitedSeat(room);
    UUID link = inviteLink(room, seat);
    doThrow(new IllegalStateException("연결 후속 실패")).when(followUp).onConnected(any(), any());

    connect(seat, key()).andExpect(status().isInternalServerError());

    Map<String, Object> party = jdbc.queryForMap("SELECT * FROM state.party WHERE id = ?", seat);
    assertThat(party.get("status")).isEqualTo("INVITED");
    assertThat(party.get("member_id")).isNull();
    assertThat(party.get("invite_phone")).isEqualTo(phone);
    assertThat(
            jdbc.queryForObject(
                "SELECT counterpart_first_connected_at FROM state.room_record WHERE id = ?",
                Object.class,
                room))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT invalidated_reason FROM state.link WHERE id = ?", String.class, link))
        .isNull();
    assertThat(actionCount(room)).isZero();
  }

  @Test
  void 같은_연결을_다시_보내도_포트는_다시_불리지_않는다() throws Exception {
    UUID room = room();
    UUID seat = invitedSeat(room);
    String key = key();
    connect(seat, key).andExpect(status().isOk());

    // 같은 키: pipeline이 처음 결과를 돌려준다
    connect(seat, key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    // 다른 키: 이미 연결됨이라 규칙이 막는다
    connect(seat, key())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    verify(followUp, times(1)).onConnected(room, seat);
  }

  @Test
  void 규칙에_막힌_연결은_포트를_부르지_않는다() throws Exception {
    UUID room = room();
    UUID seat = invitedSeat(room);
    UUID stranger = member(newPhone());

    mvcConnect(seat, stranger, key())
        .andExpect(jsonPath("$.code").value(ErrorCode.PHONE_MISMATCH.name()));

    verify(followUp, never()).onConnected(eq(room), any());
  }

  private ResultActions connect(UUID party, String key) throws Exception {
    return mvcConnect(party, me, key);
  }

  private ResultActions mvcConnect(UUID party, UUID memberId, String key) throws Exception {
    UUID inviteId =
        jdbc.queryForObject("SELECT invite_id FROM state.party WHERE id = ?", UUID.class, party);
    return mvc.perform(
        post("/api/invitations/{id}/connect", party)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"consentVersion\":\"" + CURRENT + "\",\"inviteId\":\"" + inviteId + "\"}"));
  }

  private int actionCount(UUID room) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ?", Integer.class, room);
  }

  /** 초대한 사람이 세입자로 만든 호실의 집주인 자리, 내 번호로 초대됨. */
  private UUID invitedSeat(UUID room) {
    seat(room, "TENANT", inviter, "CONNECTED", null);
    return seat(room, "LANDLORD", null, "INVITED", phone);
  }

  private UUID inviteLink(UUID room, UUID party) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.link (id, room_record_id, party_id, issued_by_member_id, kind, token_hash,"
            + " created_at, version) VALUES (?, ?, ?, ?, 'INVITE', ?, CURRENT_TIMESTAMP, 0)",
        id,
        room,
        party,
        inviter,
        LinkToken.hash(LinkToken.newToken()));
    return id;
  }

  private UUID room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '302호', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION);
    return id;
  }

  private UUID seat(UUID room, String side, UUID memberId, String seatStatus, String invitePhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, invite_phone, status, invite_id, connected_at,
           created_at, version)
        VALUES (?, ?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'INVITED' THEN gen_random_uuid() END,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        invitePhone,
        seatStatus,
        seatStatus,
        seatStatus);
    return id;
  }

  private UUID member(String verifiedPhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member (id, display_name, phone, phone_verified_at, status, created_at, version)
        VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        verifiedPhone);
    return id;
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
