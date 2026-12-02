package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.room.service.SharingService;
import java.sql.Timestamp;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 06 4-2 {@code GET /api/me/sharing}(설정 공유 내역, S-18, CONS-2·3, #747). 동의는 실제 초대·연결 API로, 그만두기·다시
 * 공유는 입구가 아직 없어 {@link SharingService}로 남긴다.
 *
 * <p>호실 ID는 만든 순서가 보이게 앞자리를 올려 가며 만든다(목록은 ID 역순).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SharingHistoryApiTest {

  /** 시·도 이름이 "테스트시"인 95로 시작하는 테스트 지역(RoomQueryApiTest와 같은 시·도). */
  private static final String REGION = "9599999992";

  /** 호실 ID 앞자리. 테스트마다 앞으로만 간다. */
  private static final AtomicLong CLOCK = new AtomicLong(System.currentTimeMillis());

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SharingService sharing;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private UUID tenant;
  private UUID landlord;
  private String landlordPhone;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '테스트시', '테스트구', '테스트동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    tenant = member(newPhone());
    landlordPhone = newPhone();
    landlord = member(landlordPhone);
  }

  @Test
  void 초대하고_연결한_호실이_각자_자기_동의만_시각_판과_함께_나온다() throws Exception {
    UUID room = invitedRoom();
    connect(room);

    list(tenant, null, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.nextCursor").doesNotExist())
        .andExpect(jsonPath("$.items[0].roomId").value(room.toString()))
        .andExpect(jsonPath("$.items[0].alias").value("공유 호실"))
        .andExpect(jsonPath("$.items[0].region.code").value(REGION))
        .andExpect(jsonPath("$.items[0].roomStatus").value("LIVING"))
        .andExpect(jsonPath("$.items[0].mySide").value("TENANT"))
        .andExpect(jsonPath("$.items[0].myStatus").value("CONNECTED"))
        .andExpect(jsonPath("$.items[0].counterpartStatus").value("CONNECTED"))
        .andExpect(jsonPath("$.items[0].joinedAway").value(false))
        .andExpect(jsonPath("$.items[0].sharingStoppedAt").doesNotExist())
        .andExpect(jsonPath("$.items[0].history.length()").value(1))
        .andExpect(jsonPath("$.items[0].history[0].type").value("SHARE_CONSENT"))
        .andExpect(jsonPath("$.items[0].history[0].consentVersion").value(shareConsent))
        .andExpect(
            jsonPath("$.items[0].history[0].at")
                .value(actionAt(room, tenant, "SHARE_CONSENT").toInstant().toString()))
        // 연결된 두 사람이라 공유 그만두기만 누를 수 있다(호실 상세와 같은 판단, #314)
        .andExpect(jsonPath("$.items[0].availableActions[0]").value("stop-sharing"));

    // 상대의 동의는 내 내역에 섞이지 않는다
    list(landlord, null, null)
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].mySide").value("LANDLORD"))
        .andExpect(jsonPath("$.items[0].history.length()").value(1))
        .andExpect(
            jsonPath("$.items[0].history[0].at")
                .value(actionAt(room, landlord, "SHARE_CONSENT").toInstant().toString()));
  }

  @Test
  void 동의하지_않은_호실과_남의_호실은_나오지_않는다() throws Exception {
    // 나만 보기로 만든 호실(동의 없음)
    UUID solo = room();
    seat(solo, "TENANT", tenant, "CONNECTED", null);
    seat(solo, "LANDLORD", null, "EMPTY", null);
    // 다른 회원이 동의한 남의 호실
    UUID others = invitedRoom();
    UUID stranger = member(newPhone());

    list(stranger, null, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty())
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    list(tenant, null, null)
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].roomId").value(others.toString()));
    // 초대만 받고 연결하지 않은 사람은 당사자가 아니다
    list(landlord, null, null).andExpect(jsonPath("$.items").isEmpty());
  }

  @Test
  void 같은_측_자리에_있던_다른_회원의_동의는_나오지_않는다() throws Exception {
    UUID room = invitedRoom();
    UUID next = member(newPhone());
    // 측과 자리는 같고 회원만 다른 상태: 자리 기준으로 고르면 앞 회원의 동의가 보인다
    jdbc.update(
        "UPDATE state.party SET member_id = ? WHERE room_record_id = ? AND side = 'TENANT'",
        next,
        room);

    list(next, null, null).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    // 앞 회원은 이제 당사자가 아니라 이 호실이 빠진다
    list(tenant, null, null).andExpect(jsonPath("$.items").isEmpty());
  }

  @Test
  void 그만두기와_다시_공유가_내_이력과_그만둔_시각에_나오고_상대에게는_상태만_보인다() throws Exception {
    UUID room = invitedRoom();
    connect(room);

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    Timestamp stoppedAt = actionAt(room, landlord, "STOP_SHARING");
    list(landlord, null, null)
        .andExpect(jsonPath("$.items[0].myStatus").value("SHARING_STOPPED"))
        .andExpect(jsonPath("$.items[0].sharingStoppedAt").value(stoppedAt.toInstant().toString()))
        .andExpect(jsonPath("$.items[0].history.length()").value(2))
        .andExpect(jsonPath("$.items[0].history[0].type").value("SHARE_CONSENT"))
        .andExpect(jsonPath("$.items[0].history[1].type").value("STOP_SHARING"))
        .andExpect(jsonPath("$.items[0].history[1].at").value(stoppedAt.toInstant().toString()))
        .andExpect(jsonPath("$.items[0].history[1].consentVersion").doesNotExist())
        .andExpect(jsonPath("$.items[0].availableActions.length()").value(1))
        .andExpect(jsonPath("$.items[0].availableActions[0]").value("resume-sharing"));
    list(tenant, null, null)
        .andExpect(jsonPath("$.items[0].myStatus").value("CONNECTED"))
        .andExpect(jsonPath("$.items[0].counterpartStatus").value("SHARING_STOPPED"))
        .andExpect(jsonPath("$.items[0].sharingStoppedAt").doesNotExist())
        .andExpect(jsonPath("$.items[0].history.length()").value(1))
        .andExpect(jsonPath("$.items[0].availableActions[0]").value("stop-sharing"));

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, 0);

    list(landlord, null, null)
        .andExpect(jsonPath("$.items[0].myStatus").value("CONNECTED"))
        .andExpect(jsonPath("$.items[0].sharingStoppedAt").doesNotExist())
        .andExpect(jsonPath("$.items[0].history.length()").value(4))
        .andExpect(jsonPath("$.items[0].history[2].type").value("RESUME_SHARING"))
        .andExpect(jsonPath("$.items[0].history[3].type").value("SHARE_CONSENT"))
        .andExpect(jsonPath("$.items[0].history[3].consentVersion").value(shareConsent))
        .andExpect(jsonPath("$.items[0].availableActions[0]").value("stop-sharing"));
  }

  @Test
  void 합류_전_기록도_내_동의가_있으면_쓴_사람에게_나온다() throws Exception {
    UUID joinedInto = room();
    seat(joinedInto, "TENANT", tenant, "CONNECTED", null);
    seat(joinedInto, "LANDLORD", null, "EMPTY", null);
    UUID before = invitedRoom();
    jdbc.update(
        "UPDATE state.room_record SET joined_into_id = ?, joined_at = CURRENT_TIMESTAMP WHERE id = ?",
        joinedInto,
        before);

    list(tenant, null, null)
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].roomId").value(before.toString()))
        .andExpect(jsonPath("$.items[0].joinedAway").value(true))
        .andExpect(jsonPath("$.items[0].history[0].type").value("SHARE_CONSENT"));
  }

  @Test
  void 커서로_다음_쪽을_이어_받고_동의하지_않은_호실은_건너뛴다() throws Exception {
    UUID oldest = invitedRoom();
    UUID solo = room();
    seat(solo, "TENANT", tenant, "CONNECTED", null);
    seat(solo, "LANDLORD", null, "EMPTY", null);
    UUID middle = invitedRoom();
    UUID newest = invitedRoom();

    list(tenant, null, 2)
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(jsonPath("$.items[0].roomId").value(newest.toString()))
        .andExpect(jsonPath("$.items[1].roomId").value(middle.toString()))
        .andExpect(jsonPath("$.nextCursor").value(middle.toString()));

    list(tenant, middle.toString(), 2)
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].roomId").value(oldest.toString()))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
  }

  @Test
  void 커서나_크기가_틀리면_VALIDATION_FAILED다() throws Exception {
    for (String query : new String[] {"size=0", "size=101", "size=abc", "cursor=not-a-uuid"}) {
      mvc.perform(get("/api/me/sharing?" + query).with(loginAs(tenant)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mvc.perform(get("/api/me/sharing")).andExpect(status().isUnauthorized());
  }

  // ---- 도움 ----

  private ResultActions list(UUID memberId, String cursor, Integer size) throws Exception {
    StringBuilder query = new StringBuilder("/api/me/sharing?");
    if (cursor != null) {
      query.append("cursor=").append(cursor).append('&');
    }
    if (size != null) {
      query.append("size=").append(size);
    }
    return mvc.perform(get(query.toString()).with(loginAs(memberId)));
  }

  /** 세입자가 만든 호실에서 집주인 번호로 초대한다(세입자의 공유 동의가 남음). */
  private UUID invitedRoom() throws Exception {
    UUID room = room();
    seat(room, "TENANT", tenant, "CONNECTED", null);
    seat(room, "LANDLORD", null, "EMPTY", null);
    mvc.perform(
            post("/api/rooms/{id}/invite", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"phone\":\""
                        + landlordPhone
                        + "\",\"consentVersion\":\""
                        + shareConsent
                        + "\",\"record\":null}"))
        .andExpect(status().isOk());
    return room;
  }

  /** 초대받은 집주인이 동의하고 연결한다(집주인의 공유 동의가 남음). */
  private void connect(UUID room) throws Exception {
    var seat =
        jdbc.queryForMap(
            "SELECT id, invite_id FROM state.party WHERE room_record_id = ? AND side = 'LANDLORD'",
            room);
    mvc.perform(
            post("/api/invitations/{id}/connect", seat.get("id"))
                .with(loginAs(landlord))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"consentVersion\":\""
                        + shareConsent
                        + "\",\"inviteId\":\""
                        + seat.get("invite_id")
                        + "\"}"))
        .andExpect(status().isOk());
  }

  private Timestamp actionAt(UUID room, UUID actor, String type) {
    return jdbc.queryForObject(
        "SELECT created_at FROM record.action"
            + " WHERE room_record_id = ? AND actor_member_id = ? AND type = ?"
            + " ORDER BY room_seq LIMIT 1",
        Timestamp.class,
        room,
        actor,
        type);
  }

  private UUID room() {
    UUID id = new UUID(CLOCK.incrementAndGet() << 16 | 0x7000L, newLsb());
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '공유 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION);
    return id;
  }

  private void seat(UUID room, String side, UUID memberId, String seatStatus, String invitePhone) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, invite_phone, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId,
        invitePhone,
        seatStatus,
        seatStatus);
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

  /** UUID 변형 비트(10)를 맞춘 아래 64비트. */
  private static long newLsb() {
    return ThreadLocalRandom.current().nextLong() & 0x3FFFFFFFFFFFFFFFL | 0x8000000000000000L;
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
