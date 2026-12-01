package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.ErrorCode;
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
 * 06 4-3 {@code POST /api/rooms/{id}/info}(ROOM-1c·1d, #752). 호실은 실제 {@code POST /api/rooms}로 만들고,
 * 처음 알린 뒤·거주 종료 같은 상태는 DB 행으로 넣는다. 내 쪽 바꾸기는 #752 협의 뒤라 지금은 {@code INVALID_STATE}다.
 *
 * <p>행동 기록은 지울 수 없는 표(A)라 테스트마다 지우지 않고 회원·키를 새로 만든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoomInfoApiTest {

  /** 앞 두 자리가 같은 테스트 지역은 시·도 이름이 같아야 한다(RegionApiTest). */
  private static final String REGION_A = "9399999901";

  private static final String REGION_B = "9399999902";
  private static final String INACTIVE_REGION = "9399999903";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private UUID owner;

  @BeforeEach
  void setUp() {
    for (String code : List.of(REGION_A, REGION_B)) {
      jdbc.update(
          "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '정보시', '정보구', ?)"
              + " ON CONFLICT DO NOTHING",
          code,
          "정보동" + code.substring(8));
    }
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong, active)"
            + " VALUES (?, '정보시', '정보구', '없어진동', false) ON CONFLICT DO NOTHING",
        INACTIVE_REGION);
    owner = member();
  }

  @Test
  void ROOM_1c_처음_알리기_전에는_주소와_별칭을_고치고_행동_기록이_남는다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);

    info(room, owner, key(), body("TENANT", REGION_B, "302호(고침)"))
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist("Idempotent-Replayed"))
        .andExpect(jsonPath("$.id").value(room.toString()))
        .andExpect(jsonPath("$.alias").value("302호(고침)"))
        .andExpect(jsonPath("$.region.code").value(REGION_B))
        .andExpect(jsonPath("$.mySide").value("TENANT"));

    Map<String, Object> row =
        jdbc.queryForMap("SELECT region_code, alias FROM state.room_record WHERE id = ?", room);
    assertThat(row).containsEntry("region_code", REGION_B).containsEntry("alias", "302호(고침)");
    Map<String, Object> action = lastAction(room);
    assertThat(action.get("type")).isEqualTo("EDIT_ROOM_INFO");
    assertThat(action.get("actor_side")).isEqualTo("TENANT");
    assertThat(action.get("before_region")).isEqualTo(REGION_A);
    assertThat(action.get("before_alias")).isEqualTo("302호");
    assertThat(action.get("before_side")).isEqualTo("TENANT");
    assertThat(action.get("after_region")).isEqualTo(REGION_B);
    assertThat(action.get("after_alias")).isEqualTo("302호(고침)");
    assertThat(action.get("after_side")).isEqualTo("TENANT");
  }

  @Test
  void 고친_뒤에도_처음_알리기_전이면_다시_고칠_수_있고_앞의_행동_기록은_그대로다() throws Exception {
    UUID room = createdRoom(owner, "LANDLORD", "010-1234-5678");
    info(room, owner, key(), body("LANDLORD", REGION_B, "첫 고침")).andExpect(status().isOk());
    List<Map<String, Object>> before = actionRows(room);

    info(room, owner, key(), body("LANDLORD", REGION_A, "두 번째 고침"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alias").value("두 번째 고침"));

    List<Map<String, Object>> after = actionRows(room);
    assertThat(after.subList(0, before.size())).isEqualTo(before); // 앞의 행동·해시는 바뀌지 않음
    assertThat(after).hasSize(before.size() + 1);
    assertThat(after.getLast().get("type")).isEqualTo("EDIT_ROOM_INFO");
    assertThat(after.getLast().get("prev_hash")).isEqualTo(before.getLast().get("hash"));
  }

  @Test
  void ROOM_1c_번호만_넣은_상대_자리는_아직_알리기_전이라_고칠_수_있다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", "010-1234-5678");

    detail(room, owner).andExpect(jsonPath("$.availableActions").value(hasItem("info")));
    info(room, owner, key(), body("TENANT", REGION_A, "고친 별칭")).andExpect(status().isOk());
  }

  @Test
  void ROOM_1d_상대를_초대한_뒤에는_INVALID_STATE이고_info가_없다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", "010-1234-5678");
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    expectRejected(
        info(room, owner, key(), body("TENANT", REGION_A, "바꾼 별칭")), ErrorCode.INVALID_STATE);
    detail(room, owner).andExpect(jsonPath("$.availableActions").value(not(hasItem("info"))));
    assertThat(alias(room)).isEqualTo("302호");
  }

  @Test
  void ROOM_1d_주소만_바꿔도_처음_알린_뒤에는_INVALID_STATE다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", "010-1234-5678");
    jdbc.update(
        "UPDATE state.party SET status = 'REJECTED' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    expectRejected(
        info(room, owner, key(), body("TENANT", REGION_B, "302호")), ErrorCode.INVALID_STATE);
    assertThat(
            jdbc.queryForObject(
                "SELECT region_code FROM state.room_record WHERE id = ?", String.class, room))
        .isEqualTo(REGION_A);
  }

  @Test
  void 거주_종료_뒤에는_INVALID_STATE다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    expectRejected(
        info(room, owner, key(), body("TENANT", REGION_A, "바꾼 별칭")), ErrorCode.INVALID_STATE);
    detail(room, owner).andExpect(jsonPath("$.availableActions").value(not(hasItem("info"))));
  }

  @Test
  void 내_쪽_바꾸기는_협의_전이라_INVALID_STATE다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);

    expectRejected(
        info(room, owner, key(), body("LANDLORD", REGION_A, "302호")), ErrorCode.INVALID_STATE);
    assertThat(
            jdbc.queryForObject(
                "SELECT created_by_side FROM state.room_record WHERE id = ?", String.class, room))
        .isEqualTo("TENANT");
  }

  @Test
  void 모두_지금과_같은_값이면_VALIDATION_FAILED이고_기록이_남지_않는다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);
    int actions = actionRows(room).size();

    expectRejected(
        info(room, owner, key(), body("TENANT", REGION_A, "302호")), ErrorCode.VALIDATION_FAILED);
    assertThat(actionRows(room)).hasSize(actions);
  }

  @Test
  void 코드표에_없거나_고를_수_없는_법정동_빈_별칭은_VALIDATION_FAILED다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);

    expectRejected(
        info(room, owner, key(), body("TENANT", INACTIVE_REGION, "302호")),
        ErrorCode.VALIDATION_FAILED);
    expectRejected(
        info(room, owner, key(), body("TENANT", "1234", "302호")), ErrorCode.VALIDATION_FAILED);
    expectRejected(
        info(room, owner, key(), body("TENANT", REGION_B, " ")), ErrorCode.VALIDATION_FAILED);
    expectRejected(
        info(room, owner, key(), body("TENANT", REGION_B, "가".repeat(51))),
        ErrorCode.VALIDATION_FAILED);
    assertThat(alias(room)).isEqualTo("302호");
  }

  @Test
  void ROOM_2a_남의_호실은_NOT_FOUND다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);

    expectRejected(
        info(room, member(), key(), body("TENANT", REGION_B, "남의 호실")), ErrorCode.NOT_FOUND);
    assertThat(alias(room)).isEqualTo("302호");
  }

  @Test
  void 같은_키로_다시_오면_새로_남기지_않고_지금_상세를_돌려준다() throws Exception {
    UUID room = createdRoom(owner, "TENANT", null);
    String key = key();
    info(room, owner, key, body("TENANT", REGION_B, "고친 별칭")).andExpect(status().isOk());
    int actions = actionRows(room).size();

    info(room, owner, key, body("TENANT", REGION_B, "고친 별칭"))
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.alias").value("고친 별칭"));
    assertThat(actionRows(room)).hasSize(actions);
  }

  // ---- 준비물

  private ResultActions info(UUID room, UUID member, String key, String body) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/info", room)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions detail(UUID room, UUID member) throws Exception {
    return mvc.perform(get("/api/rooms/{id}", room).with(loginAs(member)));
  }

  private UUID createdRoom(UUID member, String side, String counterpartPhone) throws Exception {
    String body =
        "{\"side\":\""
            + side
            + "\",\"regionCode\":\""
            + REGION_A
            + "\",\"alias\":\"302호\""
            + (counterpartPhone == null ? "" : ",\"counterpartPhone\":\"" + counterpartPhone + "\"")
            + "}";
    String response =
        mvc.perform(
                post("/api/rooms")
                    .with(loginAs(member))
                    .header("Idempotency-Key", key())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(response.replaceAll(".*\"id\"\\s*:\\s*\"([^\"]+)\".*", "$1"));
  }

  private static String body(String side, String regionCode, String alias) {
    return "{\"side\":\""
        + side
        + "\",\"regionCode\":\""
        + regionCode
        + "\",\"alias\":\""
        + alias
        + "\"}";
  }

  private static void expectRejected(ResultActions result, ErrorCode code) throws Exception {
    result
        .andExpect(status().is(code.status().value()))
        .andExpect(jsonPath("$.code").value(code.name()));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private String alias(UUID room) {
    return jdbc.queryForObject(
        "SELECT alias FROM state.room_record WHERE id = ?", String.class, room);
  }

  private List<Map<String, Object>> actionRows(UUID room) {
    return jdbc.queryForList(
        "SELECT id, room_seq, type, actor_side, payload::text AS payload,"
            + " encode(hash, 'hex') AS hash, encode(prev_hash, 'hex') AS prev_hash"
            + " FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
        room);
  }

  private Map<String, Object> lastAction(UUID room) {
    return jdbc.queryForMap(
        "SELECT type, actor_side,"
            + " payload->'before'->>'side' AS before_side,"
            + " payload->'before'->>'regionCode' AS before_region,"
            + " payload->'before'->>'alias' AS before_alias,"
            + " payload->'after'->>'side' AS after_side,"
            + " payload->'after'->>'regionCode' AS after_region,"
            + " payload->'after'->>'alias' AS after_alias"
            + " FROM record.action WHERE room_record_id = ? ORDER BY room_seq DESC LIMIT 1",
        room);
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
