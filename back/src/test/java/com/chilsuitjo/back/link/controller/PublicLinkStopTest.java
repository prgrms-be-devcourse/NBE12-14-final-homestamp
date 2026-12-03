package com.chilsuitjo.back.link.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.auth.service.MemberPhoneHmacFill;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.notification.dto.InviteSeat;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import com.chilsuitjo.back.notification.service.InvitePhoneOptOuts;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.notification.service.VerifiedPhoneOwners;
import com.chilsuitjo.back.room.service.JpaInvitePhoneOptOuts;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 06 NOTI-8a {@code POST /api/public/links/stop}(#83). 보안 설정·pipeline·실제 수신 거부 목록·room 자리 포트({@code
 * JpaInvitePhoneOptOuts})·auth 번호 잠금 회원 확인까지 띄워 부른다. 링크의 {@code phone_hmac}은 실제 초대 발급이 남기는지 따로 본다.
 */
@Import({TestcontainersConfiguration.class, PublicLinkStopTest.FailingInvitePhones.class})
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PublicLinkStopTest {

  private static final String REGION = "9799999902";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private MemberPhoneHmacFill memberHmacFill;
  @Autowired private VerifiedPhoneOwners verifiedOwners;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private FailingInvitePhones invitePhones;

  private UUID inviter;
  private UUID room;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '그만동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    inviter = member(newPhone());
    room = room("LIVING");
    seat("TENANT", inviter, "CONNECTED", null);
    // 번호 잠금 회원 확인은 HMAC을 아직 채우지 않은 회원이 하나라도 있으면 실패한다(#462). 다른 테스트가 넣은 행까지 채운다
    memberHmacFill.fillAll();
    invitePhones.reset();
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
                .content(
                    "{\"phone\":\""
                        + phone
                        + "\",\"consentVersion\":\""
                        + CURRENT
                        + "\",\"record\":null}"))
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
    // 초대한 쪽 알림은 두 번 눌러도 한 건(03 K)
    assertThat(notices())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("member_id")).isEqualTo(inviter);
          assertThat(row.get("topic")).isEqualTo("COUNTERPART_OPTED_OUT");
          assertThat(row.get("kind")).isEqualTo("INFO");
          assertThat(row.get("target_kind")).isNull();
        });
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
    // 거절된 자리는 알릴 상대가 없다(CLEARED_QUIET)
    assertThat(notices()).isEmpty();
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
  void 번호를_비우지_않았거나_회원_번호면_알림이_없다() throws Exception {
    String oldPhone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", newPhone());
    stop(link(seat, phoneHmacs.phoneHmac(oldPhone), "REINVITED")).andExpect(status().isNoContent());
    String memberPhone = newPhone();
    member(memberPhone);
    memberHmacFill.fillAll();
    stop(link(seat, phoneHmacs.phoneHmac(memberPhone), null)).andExpect(status().isNoContent());

    assertThat(notices()).isEmpty();
  }

  @Test
  void 초대한_측이_탈퇴한_자리면_번호를_비우고_알림은_없다() throws Exception {
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN', member_id = NULL"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        room);
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);

    stop(link(seat, phoneHmacs.phoneHmac(phone), null)).andExpect(status().isNoContent());

    assertThat(invitePhone(seat)).isNull();
    assertThat(actions()).extracting(row -> row.get("type")).containsExactly("OPT_OUT");
    assertThat(notices()).isEmpty();
  }

  @Test
  void 초대한_측이_공유를_그만둬도_알림은_간다() throws Exception {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        room);
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);

    stop(link(seat, phoneHmacs.phoneHmac(phone), "SHARING_STOPPED"))
        .andExpect(status().isNoContent());

    assertThat(notices()).extracting(row -> row.get("member_id")).containsExactly(inviter);
  }

  @Test
  void 번호를_비운_뒤_다른_링크로_눌러도_알림은_한_건이다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String hmac = phoneHmacs.phoneHmac(phone);
    stop(link(seat, hmac, null)).andExpect(status().isNoContent());

    stop(link(seat, hmac, "REINVITED")).andExpect(status().isNoContent());

    assertThat(actions()).hasSize(1);
    assertThat(notices()).hasSize(1);
  }

  @Test
  void 같은_링크를_동시에_두_번_눌러도_행동은_한_줄이고_둘_다_204다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);

    // 호실 행을 잡아 두 요청이 모두 pipeline 1단계(호실 잠금)에서 기다리게 한 뒤 놓는다
    List<Integer> statuses =
        whileHolding(
            "SELECT id FROM state.room_record WHERE id = '" + room + "' FOR UPDATE",
            2,
            () -> stop(token).andReturn().getResponse().getStatus(),
            () -> stop(token).andReturn().getResponse().getStatus());

    assertThat(statuses).containsExactly(204, 204);
    assertThat(notices()).hasSize(1);
    assertThat(optedOut(phone)).isTrue();
    assertThat(invitePhone(seat)).isNull();
    assertThat(actions()).extracting(row -> row.get("type")).containsExactly("OPT_OUT");
  }

  @Test
  void 가입이_같은_번호_잠금을_잡고_있으면_기다렸다가_회원으로_보고_아무것도_하지_않는다() throws Exception {
    String phone = newPhone();
    String hmac = phoneHmacs.phoneHmac(phone);
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, hmac, null);

    // 가입 완료와 같은 순서: 번호 잠금 → 회원 행(HMAC 포함). 커밋 전까지 그만 받기는 번호 잠금에서 기다린다
    List<Integer> statuses =
        whileHolding(
            () -> {
              verifiedOwners.lockAndCheckVerifiedMember(hmac);
              jdbc.update(
                  "INSERT INTO state.member (id, display_name, phone, phone_hmac, phone_verified_at,"
                      + " status, created_at, version) VALUES (?, '가입자', ?, ?, CURRENT_TIMESTAMP,"
                      + " 'ACTIVE', CURRENT_TIMESTAMP, 0)",
                  UUID.randomUUID(),
                  phone,
                  hmac);
            },
            1,
            () -> stop(token).andReturn().getResponse().getStatus());

    assertThat(statuses).containsExactly(204);
    assertThat(optedOut(phone)).isFalse();
    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 자리_번호_비우기가_실패하면_넣은_수신_거부도_되돌린다() throws Exception {
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);
    invitePhones.failNext();

    stop(token).andExpect(status().isInternalServerError());

    assertThat(optedOut(phone)).isFalse();
    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 합류_전_기록_호실이면_목록에만_넣고_자리와_행동은_그대로다() throws Exception {
    UUID into = room("LIVING");
    jdbc.update(
        "UPDATE state.room_record SET joined_into_id = ?, joined_at = CURRENT_TIMESTAMP WHERE id = ?",
        into,
        room);
    String phone = newPhone();
    UUID seat = seat("LANDLORD", null, "INVITED", phone);
    String token = link(seat, phoneHmacs.phoneHmac(phone), null);

    stop(token).andExpect(status().isNoContent());

    assertThat(optedOut(phone)).isTrue();
    assertThat(invitePhone(seat)).isEqualTo(phone);
    assertThat(actions()).isEmpty();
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

  /** 다른 트랜잭션이 이 문장으로 잠금을 잡은 채 요청들을 보내고, 요청이 {@code waiters}개 잠금을 기다리기 시작하면 놓는다. */
  @SafeVarargs
  private List<Integer> whileHolding(String lockSql, int waiters, Callable<Integer>... requests)
      throws Exception {
    return whileHolding(() -> jdbc.queryForList(lockSql), waiters, requests);
  }

  @SafeVarargs
  private List<Integer> whileHolding(Runnable hold, int waiters, Callable<Integer>... requests)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(requests.length + 1);
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try {
      Future<?> holder =
          pool.submit(() ->
              new TransactionTemplate(transactionManager)
                  .executeWithoutResult(status -> {
                    hold.run();
                    held.countDown();
                    await(release);
                  }));
      assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
      List<Future<Integer>> sent = new ArrayList<>();
      for (Callable<Integer> request : requests) {
        sent.add(pool.submit(request));
      }
      awaitLockWaiters(waiters);
      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> future : sent) {
        statuses.add(future.get(10, TimeUnit.SECONDS));
      }
      return statuses;
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** 다른 연결 {@code count}개가 잠금을 기다리기 시작할 때까지(순서를 짐작하지 않고 DB 상태로 본다). */
  private void awaitLockWaiters(int count) throws InterruptedException {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < until) {
      Integer waiting =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'"
                  + " AND pid <> pg_backend_pid()",
              Integer.class);
      if (waiting != null && waiting >= count) {
        return;
      }
      Thread.sleep(20);
    }
    throw new IllegalStateException("잠금을 기다리는 연결이 모자람");
  }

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

  private List<Map<String, Object>> notices() {
    return jdbc.queryForList(
        "SELECT * FROM state.in_app_notification WHERE room_record_id = ? ORDER BY created_at",
        room);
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

  /**
   * 실제 room 구현({@link JpaInvitePhoneOptOuts})에 넘기되, 한 번만 실패시킬 수 있는 포트. 목록을 넣은 뒤 자리 단계에서 실패하면 전체가
   * 되돌아가는지 본다.
   */
  @TestConfiguration(proxyBeanMethods = false)
  static class FailingInvitePhones implements InvitePhoneOptOuts {

    private final JpaInvitePhoneOptOuts real;
    private final AtomicBoolean failNext = new AtomicBoolean();

    FailingInvitePhones(JpaInvitePhoneOptOuts real) {
      this.real = real;
    }

    void failNext() {
      failNext.set(true);
    }

    void reset() {
      failNext.set(false);
    }

    @Override
    public InvitePhoneClearResult clearInvitePhoneForOptOut(
        UUID roomRecordId, UUID partyId, String phoneHmac) {
      if (failNext.getAndSet(false)) {
        throw new IllegalStateException("시험용 실패");
      }
      return real.clearInvitePhoneForOptOut(roomRecordId, partyId, phoneHmac);
    }

    @Override
    public List<InviteSeat> otherInviteSeats(UUID roomRecordId, UUID partyId, String phoneHmac) {
      return real.otherInviteSeats(roomRecordId, partyId, phoneHmac);
    }

    @Bean
    @Primary
    InvitePhoneOptOuts failingInvitePhoneOptOuts() {
      return this;
    }
  }
}
