package com.chilsuitjo.back.link.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.service.MemberPhoneHmacFill;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import java.util.List;
import java.util.Map;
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
 * 06 NOTI-8a {@code POST /api/public/links/stop}(#83). 보안 설정·pipeline·실제 수신 거부 목록·room 자리 포트({@code
 * JpaInvitePhoneOptOuts})·auth 번호 잠금 회원 확인까지 띄워 부른다. 링크의 {@code phone_hmac}은 실제 초대 발급이 남기는지 따로 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PublicLinkStopTest {

  private static final String REGION = "9799999902";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private MemberPhoneHmacFill memberHmacFill;

  private UUID inviter;
  private UUID room;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '그만시', '그만구', '그만동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    inviter = member(newPhone());
    room = room("LIVING");
    seat("TENANT", inviter, "CONNECTED", null);
    // 번호 잠금 회원 확인은 HMAC을 아직 채우지 않은 회원이 하나라도 있으면 실패한다(#462). 다른 테스트가 넣은 행까지 채운다
    memberHmacFill.fillAll();
  }

  @Test
  void 초대하면_링크에_받는_번호의_HMAC이_남는다() throws Exception {
    String phone = newPhone();
    seat("LANDLORD", null, "EMPTY", null);

    mvc.perform(
            post("/api/rooms/{id}/invite", room)
                .with(loginAs(inviter))
                .header("Idempotency-Key", "inv-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"" + phone + "\",\"consentVersion\":\"v1\",\"record\":null}"))
        .andExpect(status().isOk());

    assertThat(
            jdbc.queryForObject(
                "SELECT phone_hmac FROM state.link WHERE room_record_id = ?", String.class, room))
        .isEqualTo(phoneHmacs.phoneHmac(phone));
  }

  @Test
  void 비회원이_그만_받으면_목록에_들어가고_자리_번호만_비고_행동이_한_줄이다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);

    stop(token).andExpect(status().isNoContent());
    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isTrue();
    Map<String, Object> party = jdbc.queryForMap("SELECT * FROM state.party WHERE id = ?", seat);
    assertThat(party.get("status")).isEqualTo("INVITED");
    assertThat(party.get("invite_phone")).isNull();
    List<Map<String, Object>> actions = actions();
    assertThat(actions).hasSize(1);
    assertThat(actions.getFirst())
        .containsEntry("type", "OPT_OUT")
        .containsEntry("actor_key", "link:" + linkId(token));
    assertThat(String.valueOf(actions.getFirst().get("payload"))).doesNotContain(phone);
  }

  @Test
  void 인증된_회원_번호면_목록에_넣지_않고_자리도_그대로다() throws Exception {
    String phone = newPhone();
    member(phone);
    memberHmacFill.fillAll();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isFalse();
    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 번호를_고친_뒤_옛_링크면_옛_번호만_목록에_넣고_지금_자리와_행동은_그대로다() throws Exception {
    String oldPhone = newPhone();
    String newPhone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", newPhone);
    String token = link(seat, phoneHmacs.phoneHmac(oldPhone), "REINVITED");

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(oldPhone)).isTrue();
    assertThat(optedOut(newPhone)).isFalse();
    assertThat(invitePhone(seat)).isEqualTo(newPhone);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 무효가_된_링크도_번호가_같으면_자리_번호를_비운다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), "REINVITED");

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isTrue();
    assertThat(invitePhone(seat)).isNull();
    assertThat(actions()).extracting(row -> row.get("type")).containsExactly("OPT_OUT");
  }

  @Test
  void 이미_그만_받은_링크를_다시_누르면_해제_뒤_다시_초대된_번호도_건드리지_않는다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);
    stop(token).andExpect(status().isNoContent());
    // 번호 주인이 가입해 거부가 풀렸고(NOTI-8c), 탈퇴 뒤 같은 번호로 다시 초대됐다
    jdbc.update("DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", phoneHmacs.phoneHmac(phone));
    jdbc.update("UPDATE state.party SET invite_phone = ? WHERE id = ?", phone, seat);

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isFalse();
    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).hasSize(1);
  }

  @Test
  void 거절된_자리면_번호를_비우고_행동을_남긴다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "REJECTED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), "INVITE_REJECTED");

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isTrue();
    assertThat(invitePhone(seat)).isNull();
    assertThat(actions()).extracting(row -> row.get("type")).containsExactly("OPT_OUT");
  }

  @Test
  void 회원_번호_HMAC을_채우기_전이면_서버_오류이고_아무것도_남지_않는다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);
    member(newPhone()); // HMAC을 채우지 않은 회원
    try {
      stop(token).andExpect(status().isInternalServerError());

      assertThat(optedOut(phone)).isFalse();
      assertThat(invitePhone(seat)).isEqualTo(phone);
      assertThat(actions()).isEmpty();
    } finally {
      // 같은 DB를 쓰는 다른 테스트의 회원 확인이 실패하지 않게 채워 둔다
      memberHmacFill.fillAll();
    }
  }

  @Test
  void 정산_완료_호실이어도_목록에는_넣는다() throws Exception {
    room = room("SETTLED");
    seat("TENANT", inviter, "CONNECTED", null);
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isTrue();
    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 번호_HMAC이_없는_링크는_아무것도_하지_않고_성공이다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, null, null);

    stop(token).andExpect(status().isNoContent());

    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 없는_토큰과_빈_토큰은_LINK_INVALID다() throws Exception {
    stop(LinkToken.newToken())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("LINK_INVALID"));
    mvc.perform(
            post("/api/public/links/stop")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\" \"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("LINK_INVALID"));
  }

  // ---- 준비물 ----

  private ResultActions stop(String token) throws Exception {
    return mvc.perform(
        post("/api/public/links/stop")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"token\":\"" + token + "\"}"));
  }

  private boolean optedOut(String phone) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM state.sms_opt_out WHERE phone_hmac = ?)",
            Boolean.class,
            phoneHmacs.phoneHmac(phone)));
  }

  private String invitePhone(UUID seat) {
    return jdbc.queryForObject(
        "SELECT invite_phone FROM state.party WHERE id = ?", String.class, seat);
  }

  private List<Map<String, Object>> actions() {
    return jdbc.queryForList(
        "SELECT * FROM record.action WHERE room_record_id = ? ORDER BY created_at", room);
  }

  private UUID linkId(String token) {
    return jdbc.queryForObject(
        "SELECT id FROM state.link WHERE token_hash = ?", UUID.class, LinkToken.hash(token));
  }

  private String link(UUID seat, String phoneHmac, String invalidatedReason) {
    String token = LinkToken.newToken();
    jdbc.update(
        """
        INSERT INTO state.link (id, room_record_id, party_id, issued_by_member_id, kind, token_hash,
          phone_hmac, invalidated_at, invalidated_reason, created_at, version)
        VALUES (?, ?, ?, ?, 'INVITE', ?, ?,
          CASE WHEN CAST(? AS varchar) IS NULL THEN NULL ELSE CURRENT_TIMESTAMP END, ?,
          CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        seat,
        inviter,
        LinkToken.hash(token),
        phoneHmac,
        invalidatedReason,
        invalidatedReason);
    return token;
  }

  private UUID room(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, ended_at, settled_at, created_at, version)
        VALUES (?, ?, '302호', ?, 'TENANT',
          CASE WHEN CAST(? AS varchar) = 'LIVING' THEN NULL ELSE CURRENT_TIMESTAMP END,
          CASE WHEN CAST(? AS varchar) = 'SETTLED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION,
        status,
        status,
        status);
    return id;
  }

  private UUID seat(String side, UUID memberId, String status, String invitePhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, invite_phone, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        invitePhone,
        status,
        status);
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

  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
