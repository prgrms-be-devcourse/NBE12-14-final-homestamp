package com.chilsuitjo.back.auth.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.service.AuthTokenService;
import com.chilsuitjo.back.auth.service.MemberPhoneHmacFill;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.member.repository.MemberRepository;
import com.chilsuitjo.back.member.service.MemberLoginService;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.notification.service.VerifiedPhoneOwners;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 06 4-1 {@code POST /api/me/withdraw}(KEEP-4c·4d·4f, 03 L "탈퇴", #424). 보안 설정·실제 DB 함수({@code
 * record.purge_member_acknowledgements})까지 띄운다.
 *
 * <p>아직 하지 않는 것(#424): 열린 확인 요청 닫기, 보낸 초대 링크 무효, 상대 알림, 초안·혼자 쓴 호실 삭제. 그래서 여기서 보지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WithdrawApiTest {

  private static final String PASSWORD = "homestamp123";

  /** {@code InvitationApiTest}와 같은 법정동(시·도 97). 다른 이름을 쓰면 법정동 목록 테스트에 시·도가 둘로 보인다. */
  private static final String REGION = "9799999901";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AuthTokenService tokens;
  @Autowired private MemberLoginService memberLogins;
  @Autowired private PhoneHmacs hmacs;
  @Autowired private InAppNotifier notifier;
  @Autowired private MemberPhoneHmacFill hmacFill;
  @Autowired private VerifiedPhoneOwners phoneOwners;
  @Autowired private MemberRepository memberRows;
  @Autowired private PlatformTransactionManager transactionManager;

  private final List<UUID> created = new ArrayList<>();
  private String email;
  private String phone;
  private UUID me;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '초대동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    email = "withdraw-" + UUID.randomUUID() + "@example.com";
    phone = newPhone();
    me = member(email, phone);
  }

  /**
   * 토큰 행은 다른 테스트({@code AuthTokenServiceTest})가 전체 행 수를 세므로 남기지 않는다. 번호는 있는데 HMAC이 빈 회원 행도 남기지 않는다:
   * 하나라도 남으면 {@code MemberPhoneHmacService.isVerifiedActive}를 쓰는 다른 테스트가 모두 예외를 낸다(테스트가 중간에 실패한
   * 경우).
   */
  @AfterEach
  void cleanUp() {
    for (UUID id : created) {
      jdbc.update("DELETE FROM state.refresh_token WHERE member_id = ?", id);
      jdbc.update("DELETE FROM state.in_app_notification WHERE member_id = ?", id);
      jdbc.queryForList(
              "SELECT phone FROM state.member WHERE id = ? AND phone IS NOT NULL AND phone_hmac IS NULL",
              String.class,
              id)
          .forEach(left ->
              jdbc.update(
                  "UPDATE state.member SET phone_hmac = ? WHERE id = ? AND phone = ?",
                  hmacs.phoneHmac(left),
                  id,
                  left));
    }
  }

  // ---- 비밀번호 다시 입력(KEEP-4c) ----

  @Test
  void KEEP_4c_틀린_비밀번호면_PASSWORD_MISMATCH이고_아무것도_바뀌지_않는다() throws Exception {
    acknowledge(me);
    UUID room = room();
    seat(room, "TENANT", me, "CONNECTED");

    expectProblem(withdraw(me, "{\"password\":\"wrong-pass1\"}"), ErrorCode.PASSWORD_MISMATCH);

    assertThat(memberRow(me).get("status")).isEqualTo("ACTIVE");
    assertThat(memberRow(me).get("email")).isEqualTo(email);
    assertThat(acknowledgements(me)).isOne();
    assertThat(seatStatus(room, "TENANT")).isEqualTo("CONNECTED");
  }

  @Test
  void KEEP_4c_비밀번호_없이_탈퇴하면_PASSWORD_MISMATCH() throws Exception {
    expectProblem(withdraw(me, "{}"), ErrorCode.PASSWORD_MISMATCH);
    expectProblem(withdraw(me, "{\"password\":\"\"}"), ErrorCode.PASSWORD_MISMATCH);
    expectProblem(
        mvc.perform(post("/api/me/withdraw").with(loginAs(me))), ErrorCode.PASSWORD_MISMATCH);

    assertThat(memberRow(me).get("status")).isEqualTo("ACTIVE");
  }

  @Test
  void 로그인하지_않았으면_LOGIN_REQUIRED() throws Exception {
    expectProblem(
        mvc.perform(
            post("/api/me/withdraw")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(PASSWORD))),
        ErrorCode.LOGIN_REQUIRED);
  }

  // ---- 회원 가림·확인 기록·토큰(03 L, KEEP-4f) ----

  @Test
  void 탈퇴하면_신원_칸을_지우고_행은_남기며_다시_로그인할_수_없다() throws Exception {
    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    Map<String, Object> row = memberRow(me);
    assertThat(row.get("status")).isEqualTo("WITHDRAWN");
    assertThat(row.get("withdrawn_at")).isNotNull();
    assertThat(row.get("email")).isNull();
    assertThat(row.get("password_hash")).isNull();
    assertThat(row.get("display_name")).isNull();
    assertThat(row.get("phone")).isNull();
    assertThat(row.get("phone_verified_at")).isNull();
    assertThat(row.get("sms_enabled")).isEqualTo(false);
    assertThat(memberLogins.authenticate(email, PASSWORD)).isEmpty();
  }

  @Test
  void KEEP_4f_확인_기록은_삭제_기록을_남기고_지워진다() throws Exception {
    acknowledge(me);
    acknowledge(me);
    UUID[] ids =
        jdbc.queryForList(
                "SELECT id FROM record.member_acknowledgement WHERE member_id = ?", UUID.class, me)
            .toArray(UUID[]::new);

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    assertThat(acknowledgements(me)).isZero();
    for (UUID id : ids) {
      assertThat(
              jdbc.queryForObject(
                  "SELECT reason FROM log.deletion_log"
                      + " WHERE target_kind = 'MEMBER_ACKNOWLEDGEMENT' AND target_id = ?",
                  String.class,
                  id))
          .isEqualTo("WITHDRAWAL");
    }
  }

  @Test
  void 모든_기기의_리프레시_토큰_행을_지운다() throws Exception {
    tokens.issue(me);
    tokens.refresh(tokens.issue(me).refreshToken()); // 폐기된 앞 토큰과 사슬(replaced_by_id)도 남김

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    // 폐기만 하면 만료(14일)까지 남아 탈퇴 파기 5일보다 길다(#775). 폐기된 행까지 모두 지운다
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.refresh_token WHERE member_id = ?", Integer.class, me))
        .isZero();
  }

  @Test
  void 이미_탈퇴했으면_남은_토큰으로_다시_탈퇴해도_LOGIN_REQUIRED() throws Exception {
    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    expectProblem(withdraw(me, body(PASSWORD)), ErrorCode.LOGIN_REQUIRED);
    expectProblem(mvc.perform(get("/api/me").with(loginAs(me))), ErrorCode.LOGIN_REQUIRED);
  }

  @Test
  void KEEP_4d_지운_이메일과_번호로_새_계정을_만들어도_옛_호실은_비어_있다() throws Exception {
    UUID room = room();
    seat(room, "TENANT", me, "CONNECTED");
    seat(room, "LANDLORD", member(newEmail(), newPhone()), "CONNECTED");

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());
    UUID again = member(email, phone);

    mvc.perform(get("/api/rooms").with(loginAs(again)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty());
    expectProblem(
        mvc.perform(get("/api/rooms/{id}", room).with(loginAs(again))), ErrorCode.NOT_FOUND);
  }

  // ---- 호실 자리와 접근 차단(03 B "탈퇴") ----

  @Test
  void 연결된_자리는_탈퇴함이_되고_행동_기록을_남기지_않는다() throws Exception {
    UUID shared = room();
    seat(shared, "TENANT", me, "CONNECTED");
    seat(shared, "LANDLORD", member(newEmail(), newPhone()), "CONNECTED");

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    assertThat(seatStatus(shared, "TENANT")).isEqualTo("WITHDRAWN");
    assertThat(seatStatus(shared, "LANDLORD")).isEqualTo("CONNECTED");
    Map<String, Object> mine =
        jdbc.queryForMap(
            "SELECT * FROM state.party WHERE room_record_id = ? AND side = 'TENANT'", shared);
    assertThat(mine.get("member_id")).isEqualTo(me);
    // 행동 기록이 아니다(05 2-3 "계정(호실 밖)")
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ?",
                Integer.class,
                shared))
        .isZero();
  }

  @Test
  void KEEP_4e_탈퇴_전_안내가_센_호실과_탈퇴가_자리를_바꾸는_호실이_같다() throws Exception {
    UUID shared = room();
    seat(shared, "TENANT", me, "CONNECTED");
    seat(shared, "LANDLORD", member(newEmail(), newPhone()), "CONNECTED");
    connectedOnce(shared);
    UUID solo = room();
    seat(solo, "TENANT", me, "CONNECTED");
    seatInvited(solo, "LANDLORD", newPhone());
    UUID bothWithdrawn = room();
    seat(bothWithdrawn, "TENANT", me, "CONNECTED");
    seat(bothWithdrawn, "LANDLORD", member(newEmail(), newPhone()), "WITHDRAWN");
    connectedOnce(bothWithdrawn);

    mvc.perform(get("/api/me/withdraw-preview").with(loginAs(me)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.sharedRooms").value(1))
        .andExpect(jsonPath("$.soloRooms").value(1))
        .andExpect(jsonPath("$.deletedOnBothWithdrawn").value(1));
    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    // 안내의 세 칸 합(3)이 탈퇴가 자리를 바꾼 호실과 같다(같은 WithdrawalRooms 범위, #461)
    assertThat(
            jdbc.queryForList(
                "SELECT room_record_id FROM state.party WHERE member_id = ? AND status = 'WITHDRAWN'",
                UUID.class,
                me))
        .containsExactlyInAnyOrder(shared, solo, bothWithdrawn);
  }

  // ---- 임시 막음: 공유를 그만둔 적 있는 호실(#314) ----

  @Test
  void 내가_공유를_그만둔_호실이_있으면_탈퇴_전체가_되돌아간다() throws Exception {
    assertWithdrawRolledBackWhenStopped("TENANT");
  }

  @Test
  void 상대가_공유를_그만둔_호실이_있어도_탈퇴_전체가_되돌아간다() throws Exception {
    assertWithdrawRolledBackWhenStopped("LANDLORD");
  }

  /**
   * 다시 계산(#314)이 없는 동안 공유를 그만둔 시각이 남은 호실이 하나라도 있으면 막는다. 다른 호실의 자리·회원 가림·확인 기록·토큰도 바뀌지 않아야 한다.
   *
   * @param stoppedSide 그 호실에서 공유를 그만둔 측(나는 {@code TENANT})
   */
  private void assertWithdrawRolledBackWhenStopped(String stoppedSide) throws Exception {
    acknowledge(me);
    tokens.issue(me);
    UUID shared = room();
    seat(shared, "TENANT", me, "CONNECTED");
    seat(shared, "LANDLORD", member(newEmail(), newPhone()), "CONNECTED");
    UUID stopped = room();
    seat(stopped, "TENANT", me, "CONNECTED");
    seat(stopped, "LANDLORD", member(newEmail(), newPhone()), "CONNECTED");
    Instant stoppedAt = Instant.parse("2026-11-20T00:00:00Z");
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = ?",
        Timestamp.from(stoppedAt),
        stopped,
        stoppedSide);

    expectProblem(withdraw(me, body(PASSWORD)), ErrorCode.INTERNAL_ERROR);

    Map<String, Object> row = memberRow(me);
    assertThat(row.get("status")).isEqualTo("ACTIVE");
    assertThat(row.get("email")).isEqualTo(email);
    assertThat(row.get("phone")).isEqualTo(phone);
    assertThat(row.get("phone_hmac")).isEqualTo(hmacs.phoneHmac(phone));
    assertThat(acknowledgements(me)).isOne();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.refresh_token WHERE member_id = ? AND revoked_at IS NULL",
                Integer.class,
                me))
        .isOne();
    assertThat(seatStatus(shared, "TENANT")).isEqualTo("CONNECTED");
    assertThat(seatStatus(stopped, stoppedSide)).isEqualTo("SHARING_STOPPED");
    assertThat(
            jdbc.queryForObject(
                "SELECT sharing_stopped_at FROM state.party WHERE room_record_id = ? AND side = ?",
                Timestamp.class,
                stopped,
                stoppedSide))
        .isEqualTo(Timestamp.from(stoppedAt));
  }

  // ---- 본인 서비스 안 알림(03 K, 05 in_app_notification "탈퇴하면 바로 삭제", #424) ----

  @Test
  void 탈퇴하면_내가_받은_알림은_모두_지워지고_상대가_받은_알림은_남는다() throws Exception {
    UUID room = room();
    seat(room, "TENANT", me, "CONNECTED");
    UUID landlord = member(newEmail(), newPhone());
    seat(room, "LANDLORD", landlord, "CONNECTED");
    inTransaction(() -> {
      notifier.notify(InfoCommand.account(me, InAppTopic.PHONE_VERIFICATION_RELEASED));
      notifier.notify(new InfoCommand(me, room, InAppTopic.REPAIR_PHOTO_ADDED, null));
      notifier.notify(new InfoCommand(landlord, room, InAppTopic.REPAIR_PHOTO_ADDED, null));
      return null;
    });
    assertThat(notificationsOf(me)).isEqualTo(2);

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    assertThat(notificationsOf(me)).isZero();
    // 상대가 받은 알림은 남고, 상대 탈퇴 알림(KEEP-4b, #601)이 하나 더해진다
    assertThat(topicsOf(landlord))
        .containsExactlyInAnyOrder("REPAIR_PHOTO_ADDED", "COUNTERPART_WITHDRAWN");
  }

  // ---- 번호 HMAC(#466) ----

  @Test
  void 탈퇴하면_번호_HMAC도_비고_그_번호는_인증된_활동_회원이_아니다() throws Exception {
    // 다른 테스트가 커밋한 채로 둔 HMAC 빈 행이 있으면 회원 확인이 예외를 내므로 먼저 채운다(MemberPhoneHmacTest와 같음)
    hmacFill.fillAll();
    String hmac = hmacs.phoneHmac(phone);
    assertThat(memberRow(me).get("phone_hmac")).isEqualTo(hmac);
    assertThat(inTransaction(() -> phoneOwners.lockAndCheckVerifiedMember(hmac))).isTrue();

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    Map<String, Object> row = memberRow(me);
    assertThat(row.get("phone")).isNull();
    assertThat(row.get("phone_hmac")).isNull();
    assertThat(row.get("phone_verified_at")).isNull();
    assertThat(inTransaction(() -> phoneOwners.lockAndCheckVerifiedMember(hmac))).isFalse();
  }

  @Test
  void 탈퇴_전에_읽은_번호로_늦게_HMAC을_채워도_아무것도_쓰지_않는다() throws Exception {
    // V15 전 행처럼 HMAC이 비어 있던 회원. 채우기가 번호를 읽은 뒤 탈퇴가 먼저 커밋된 경우(#462 채우기)
    jdbc.update("UPDATE state.member SET phone_hmac = NULL WHERE id = ?", me);

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    assertThat(inTransaction(() -> memberRows.fillPhoneHmac(me, phone, hmacs.phoneHmac(phone))))
        .isZero();
    assertThat(memberRow(me).get("phone_hmac")).isNull();
    assertThat(memberRow(me).get("phone")).isNull();
  }

  @Test
  void 탈퇴_뒤_남은_액세스_토큰으로는_호실을_만들_수_없다() throws Exception {
    // 탈퇴한 회원의 연결된 자리가 새로 생기지 않게 호실 만들기도 회원 행을 공유 잠금하고 본다(#424 리뷰)
    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    expectProblem(
        mvc.perform(
            post("/api/rooms")
                .with(loginAs(me))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"side\":\"TENANT\",\"regionCode\":\"%s\",\"alias\":\"302호\"}"
                        .formatted(REGION))),
        ErrorCode.LOGIN_REQUIRED);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.party WHERE member_id = ?", Integer.class, me))
        .isZero();
  }

  @Test
  void 탈퇴_뒤_남은_액세스_토큰으로는_호실을_읽을_수_없고_목록에서도_빠진다() throws Exception {
    UUID room = room();
    seat(room, "TENANT", me, "CONNECTED");
    UUID landlord = member(newEmail(), newPhone());
    seat(room, "LANDLORD", landlord, "CONNECTED");

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    expectProblem(mvc.perform(get("/api/rooms/{id}", room).with(loginAs(me))), ErrorCode.NOT_FOUND);
    expectProblem(
        mvc.perform(get("/api/rooms/{id}/parts", room).with(loginAs(me))), ErrorCode.NOT_FOUND);
    mvc.perform(get("/api/rooms").with(loginAs(me)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty());
    // 남은 사람은 그대로 본다. 상대 자리는 탈퇴함이다
    mvc.perform(get("/api/rooms/{id}", room).with(loginAs(landlord)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.counterpartStatus").value("WITHDRAWN"));
  }

  @Test
  void KEEP_4a_상대가_연결된_적_없는_호실의_초대는_받은_사람에게서_사라지고_연결할_수_없다() throws Exception {
    UUID room = room();
    seat(room, "TENANT", me, "CONNECTED");
    String inviteePhone = newPhone();
    UUID invitee = member(newEmail(), inviteePhone);
    UUID invited = seatInvited(room, "LANDLORD", inviteePhone);
    mvc.perform(get("/api/invitations").with(loginAs(invitee)))
        .andExpect(jsonPath("$.length()").value(1));

    withdraw(me, body(PASSWORD)).andExpect(status().isNoContent());

    mvc.perform(get("/api/invitations").with(loginAs(invitee)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
    expectProblem(
        mvc.perform(
            post("/api/invitations/{id}/connect", invited)
                .with(loginAs(invitee))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"consentVersion\":\"v1\",\"inviteId\":\"%s\"}".formatted(invited))),
        ErrorCode.NOT_FOUND);
    expectProblem(
        mvc.perform(
            post("/api/invitations/{id}/reject", invited)
                .with(loginAs(invitee))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"inviteId\":\"%s\"}".formatted(invited))),
        ErrorCode.NOT_FOUND);
    assertThat(seatStatus(room, "LANDLORD")).isEqualTo("INVITED");
  }

  // ---- 준비물 ----

  private ResultActions withdraw(UUID memberId, String json) throws Exception {
    return mvc.perform(
        post("/api/me/withdraw")
            .with(loginAs(memberId))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json));
  }

  private static String body(String password) {
    return "{\"password\":\"%s\"}".formatted(password);
  }

  private static void expectProblem(ResultActions result, ErrorCode code) throws Exception {
    result
        .andExpect(status().is(code.status().value()))
        .andExpect(jsonPath("$.code").value(code.name()));
  }

  private UUID member(String memberEmail, String memberPhone) {
    UUID id = UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO state.member (id, email, password_hash, display_name, phone, phone_hmac,"
            + " phone_verified_at, status, created_at, version)"
            + " VALUES (?, ?, ?, '정서윤', ?, ?, ?, 'ACTIVE', ?, 0)",
        id,
        memberEmail,
        passwordEncoder.encode(PASSWORD),
        memberPhone,
        hmacs.phoneHmac(memberPhone),
        now,
        now);
    created.add(id);
    return id;
  }

  private <T> T inTransaction(Supplier<T> work) {
    return new TransactionTemplate(transactionManager).execute(status -> work.get());
  }

  private Integer notificationsOf(UUID memberId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.in_app_notification WHERE member_id = ?",
        Integer.class,
        memberId);
  }

  private List<String> topicsOf(UUID memberId) {
    return jdbc.queryForList(
        "SELECT topic FROM state.in_app_notification WHERE member_id = ?", String.class, memberId);
  }

  private void acknowledge(UUID memberId) {
    jdbc.update(
        "INSERT INTO record.member_acknowledgement (id, member_id, kind, text_version, agreed_at,"
            + " created_at) VALUES (?, ?, 'TERMS_AGREED', '2026-11-12', CURRENT_TIMESTAMP,"
            + " CURRENT_TIMESTAMP)",
        UUID.randomUUID(),
        memberId);
  }

  private Integer acknowledgements(UUID memberId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.member_acknowledgement WHERE member_id = ?",
        Integer.class,
        memberId);
  }

  private Map<String, Object> memberRow(UUID memberId) {
    return jdbc.queryForMap("SELECT * FROM state.member WHERE id = ?", memberId);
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

  /** 상대 측 회원이 연결된 적 있는 호실로 만든다(06 KEEP-4a의 반대). */
  private void connectedOnce(UUID room) {
    jdbc.update(
        "UPDATE state.room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        room);
  }

  private void seat(UUID room, String side, UUID memberId, String seatStatus) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId,
        seatStatus);
  }

  private UUID seatInvited(UUID room, String side, String invitePhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, invite_phone, invite_id, status, created_at, version)
        VALUES (?, ?, ?, ?, ?, 'INVITED', CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        invitePhone,
        id);
    return id;
  }

  private String seatStatus(UUID room, String side) {
    return jdbc.queryForObject(
        "SELECT status FROM state.party WHERE room_record_id = ? AND side = ?",
        String.class,
        room,
        side);
  }

  /** {@code ux_member_phone}에 걸리지 않게 테스트마다 다른 번호. */
  private static String newPhone() {
    return "010%08d".formatted(ThreadLocalRandom.current().nextInt(100_000_000));
  }

  private static String newEmail() {
    return "withdraw-" + UUID.randomUUID() + "@example.com";
  }
}
