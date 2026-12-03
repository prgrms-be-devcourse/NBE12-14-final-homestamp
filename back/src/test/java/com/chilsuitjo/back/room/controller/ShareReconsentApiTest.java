package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.PREVIOUS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * 06 4-3 {@code POST /api/rooms/{id}/share-consent}와 {@code availableActions}의 {@code
 * reconsent-sharing}(03 6-2 "문구가 바뀌면 그 호실 기록에서 다시 동의", CONS-2c). 옛 판 동의는 pipeline으로 바로 남겨 배포 전 기록을
 * 흉내 낸다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ShareReconsentApiTest {

  private static final String ACTION = "reconsent-sharing";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ActionPipeline pipeline;

  @Value("${terms.version.share-consent}")
  private String current;

  private UUID room;
  private UUID tenant;
  private UUID landlord;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    tenant = member();
    landlord = member();
    room = room("LIVING");
    seat(room, "TENANT", tenant, "CONNECTED");
    seat(room, "LANDLORD", landlord, "CONNECTED");
  }

  @Test
  void 옛_판으로_동의한_사람에게만_다시_동의를_묻고_동의하면_지금_판_한_줄이_더해진다() throws Exception {
    consent(room, tenant, PREVIOUS);
    consent(room, landlord, current);

    detail(room, tenant).andExpect(jsonPath("$.availableActions", hasItem(ACTION)));
    detail(room, landlord).andExpect(jsonPath("$.availableActions", not(hasItem(ACTION))));

    reconsent(room, tenant, key(), current)
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(RoomPartController.REPLAYED))
        .andExpect(jsonPath("$.myStatus").value("CONNECTED"));

    // 옛 판 기록은 그대로 두고 지금 판 한 줄이 뒤에 붙는다
    assertThat(versions(room, tenant)).containsExactly(PREVIOUS, current);
    detail(room, tenant).andExpect(jsonPath("$.availableActions", not(hasItem(ACTION))));
  }

  @Test
  void 동의하지_않았으면_지금_판으로_남지_않고_옛_판_요청은_VERSION_CONFLICT다() throws Exception {
    consent(room, tenant, PREVIOUS);

    reconsent(room, tenant, key(), PREVIOUS)
        .andExpect(jsonPath("$.code").value(ErrorCode.VERSION_CONFLICT.name()));
    reconsent(room, tenant, key(), null)
        .andExpect(jsonPath("$.code").value(ErrorCode.CONSENT_REQUIRED.name()));

    assertThat(versions(room, tenant)).containsExactly(PREVIOUS);
    detail(room, tenant).andExpect(jsonPath("$.availableActions", hasItem(ACTION)));
  }

  @Test
  void 같은_키는_재실행이고_이미_지금_판이면_INVALID_STATE다() throws Exception {
    consent(room, tenant, PREVIOUS);
    String key = key();

    reconsent(room, tenant, key, current).andExpect(status().isOk());
    reconsent(room, tenant, key, current)
        .andExpect(status().isOk())
        .andExpect(header().string(RoomPartController.REPLAYED, "true"));
    reconsent(room, tenant, key(), current)
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    assertThat(versions(room, tenant)).containsExactly(PREVIOUS, current);
  }

  @Test
  void 다른_키로_동시에_와도_지금_판_동의는_한_줄이다() throws Exception {
    consent(room, tenant, PREVIOUS);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        Callable<Integer> call =
            () -> {
              start.await();
              return reconsent(room, tenant, key(), current).andReturn().getResponse().getStatus();
            };
        results.add(pool.submit(call));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> result : results) {
        statuses.add(result.get());
      }
      assertThat(statuses).containsExactlyInAnyOrder(200, 409);
    } finally {
      pool.shutdownNow();
    }
    assertThat(versions(room, tenant)).containsExactly(PREVIOUS, current);
  }

  @Test
  void 호실과_사람마다_따로_본다() throws Exception {
    UUID other = room("LIVING");
    seat(other, "TENANT", tenant, "CONNECTED");
    seat(other, "LANDLORD", null, "EMPTY");
    consent(room, tenant, PREVIOUS);
    consent(other, tenant, PREVIOUS);
    consent(room, landlord, PREVIOUS);

    reconsent(room, tenant, key(), current).andExpect(status().isOk());

    detail(room, tenant).andExpect(jsonPath("$.availableActions", not(hasItem(ACTION))));
    detail(other, tenant).andExpect(jsonPath("$.availableActions", hasItem(ACTION)));
    detail(room, landlord).andExpect(jsonPath("$.availableActions", hasItem(ACTION)));
    assertThat(versions(other, tenant)).containsExactly(PREVIOUS);
    assertThat(versions(room, landlord)).containsExactly(PREVIOUS);
  }

  @Test
  void 남의_호실은_NOT_FOUND고_기록이_남지_않는다() throws Exception {
    consent(room, tenant, PREVIOUS);
    UUID stranger = member();

    reconsent(room, stranger, key(), current).andExpect(status().isNotFound());
    assertThat(versions(room, stranger)).isEmpty();
  }

  @Test
  void 동의_기록이_없거나_공유를_그만둔_사람은_묻지_않는다() throws Exception {
    // 동의 기록 없음(초대하지 않은 혼자 기록과 같음)
    detail(room, tenant).andExpect(jsonPath("$.availableActions", not(hasItem(ACTION))));
    reconsent(room, tenant, key(), current)
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    // 공유를 그만둔 사람은 다시 공유 경로(지금 판 요구)로 간다
    consent(room, landlord, PREVIOUS);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND member_id = ?",
        room,
        landlord);
    detail(room, landlord)
        .andExpect(jsonPath("$.availableActions", not(hasItem(ACTION))))
        .andExpect(jsonPath("$.availableActions", hasItem("resume-sharing")));
    reconsent(room, landlord, key(), current)
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
    assertThat(versions(room, landlord)).containsExactly(PREVIOUS);
  }

  @Test
  void 정산_완료_호실도_다시_동의를_받지만_다른_쓰기는_열리지_않는다() throws Exception {
    UUID settled = room("SETTLED");
    seat(settled, "TENANT", tenant, "CONNECTED");
    seat(settled, "LANDLORD", landlord, "CONNECTED");
    consent(settled, tenant, PREVIOUS);
    List<String> before = actions(settled, tenant);
    assertThat(before).contains(ACTION);

    reconsent(settled, tenant, key(), current).andExpect(status().isOk());

    List<String> after = actions(settled, tenant);
    assertThat(after).containsExactlyInAnyOrderElementsOf(without(before, ACTION));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.room_record WHERE id = ?", String.class, settled))
        .isEqualTo("SETTLED");
    assertThat(versions(settled, tenant)).containsExactly(PREVIOUS, current);
  }

  private void consent(UUID roomId, UUID memberId, String version) {
    pipeline.executeAll(
        ActionBatch.of(roomId, Actor.member(memberId), key())
            .record(ActionType.SHARE_CONSENT, Map.of("consentVersion", version)));
  }

  private List<String> versions(UUID roomId, UUID memberId) {
    return jdbc.queryForList(
        "SELECT payload->>'consentVersion' FROM record.action WHERE room_record_id = ?"
            + " AND actor_member_id = ? AND type = 'SHARE_CONSENT' ORDER BY room_seq",
        String.class,
        roomId,
        memberId);
  }

  private List<String> actions(UUID roomId, UUID memberId) throws Exception {
    String body =
        detail(roomId, memberId)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(body, "$.availableActions");
  }

  private static List<String> without(List<String> names, String name) {
    List<String> copy = new ArrayList<>(names);
    copy.remove(name);
    return copy;
  }

  private ResultActions detail(UUID roomId, UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}", roomId).with(loginAs(memberId)));
  }

  private ResultActions reconsent(UUID roomId, UUID memberId, String key, String version)
      throws Exception {
    var request =
        post("/api/rooms/{id}/share-consent", roomId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key);
    if (version != null) {
      request
          .contentType(MediaType.APPLICATION_JSON)
          .content("{\"consentVersion\":\"" + version + "\"}");
    }
    return mvc.perform(request);
  }

  private UUID room(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, ended_at, settled_at, created_at,
           version)
        VALUES (?, '9999999999', '테스트 호실', ?, 'TENANT',
          CASE WHEN CAST(? AS varchar) = 'SETTLED' THEN CURRENT_TIMESTAMP END,
          CASE WHEN CAST(? AS varchar) = 'SETTLED' THEN CURRENT_TIMESTAMP END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        status,
        status,
        status);
    return id;
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void seat(UUID roomId, String side, UUID memberId, String status) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP END,
          CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        roomId,
        side,
        memberId,
        status,
        status);
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
