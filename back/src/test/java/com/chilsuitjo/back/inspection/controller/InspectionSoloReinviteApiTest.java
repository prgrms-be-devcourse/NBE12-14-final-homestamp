package com.chilsuitjo.back.inspection.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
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
 * 상대 없음으로 혼자 잠근 입주 점검을 상대 초대 때 확인 요청에 잇는다(#459, 03 1-1 "상대가 나중에 오면", 03 H "잠긴 뒤", #392). 확인 요청 → 혼자
 * 잠그기 → 초대를 진짜 API로 차례로 부르고, 응답 요청·통지는 DB {@code WaitService}와 {@code InviteRequestLinker}가
 * 남긴다({@code RoomInviteApiTest}와 같은 설정).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspectionSoloReinviteApiTest {

  /** 이 테스트의 법정동(시·도 94). */
  private static final String REGION = "9499999901";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  private UUID room;
  private UUID tenant;
  private UUID landlordSeat;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '점검시', '점검구', '점검동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, ?, '302호', DATE '2026-03-01', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room,
        REGION);
    tenant = member();
    seat("TENANT", tenant, "CONNECTED");
    landlordSeat = seat("LANDLORD", null, "EMPTY");
    part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, (SELECT id FROM state.part_template ORDER BY sort_order LIMIT 1), '안방', '천장', 0,
               CURRENT_TIMESTAMP, 0
        """,
        part,
        room);
  }

  @Test
  void 상대_없이_혼자_잠근_점검은_초대하면_확인_요청이_열리고_잠금은_그대로다() throws Exception {
    UUID inspection = soloLockedWith(2);
    Map<String, Object> lockedBefore = inspectionRow(inspection);
    List<Map<String, Object>> stampsBefore = stamps(inspection);
    // 상대가 없어 확인 요청을 열지 않았다(상태만 확인 요청, #218)
    assertThat(requests()).isEmpty();

    invite(null).andExpect(status().isOk());

    Map<String, Object> request = singleRequest();
    assertThat(request)
        .containsEntry("kind", "INSPECTION_CONFIRM")
        .containsEntry("inspection_id", inspection)
        .containsEntry("requested_by_side", "TENANT")
        .containsEntry("status", "WAITING");
    // 호실 초대 문자와 별도로 그 점검 링크로 요청 통지가 간다
    UUID inspectionLink =
        jdbc.queryForObject(
            "SELECT id FROM state.link WHERE room_record_id = ? AND inspection_id = ?",
            UUID.class,
            room,
            inspection);
    assertThat(notices())
        .extracting(n -> List.of(n.get("kind"), String.valueOf(n.get("response_request_id"))))
        .containsExactlyInAnyOrder(
            List.of("INVITE", "null"), List.of("REQUEST", request.get("id").toString()));
    assertThat(notices())
        .filteredOn(n -> "REQUEST".equals(n.get("kind")))
        .singleElement()
        .satisfies(n -> {
          assertThat(n).containsEntry("link_id", inspectionLink);
          assertThat(n).containsEntry("recipient_party_id", landlordSeat);
        });
    // 잠금·판은 그대로이고 다시 잠그지 않는다
    assertThat(inspectionRow(inspection))
        .containsEntry("status", "LOCKED")
        .containsEntry("lock_reason", "SOLO")
        .containsEntry("locked_at", lockedBefore.get("locked_at"))
        .containsEntry("version", lockedBefore.get("version"));
    assertThat(stamps(inspection)).isEqualTo(stampsBefore);
    assertThat(lockActions(inspection)).isEqualTo(1);
    mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LOCKED"))
        .andExpect(jsonPath("$.lockReason").value("SOLO"));
  }

  @Test
  void 혼자_잠근_점검을_공유해_초대하면_초대_문자_한_통에_요청을_붙인다() throws Exception {
    UUID inspection = soloLockedWith(1);

    invite(inspection).andExpect(status().isOk());

    Map<String, Object> request = singleRequest();
    assertThat(request).containsEntry("inspection_id", inspection);
    assertThat(notices())
        .singleElement()
        .satisfies(n -> {
          assertThat(n).containsEntry("kind", "INVITE");
          assertThat(n).containsEntry("response_request_id", request.get("id"));
        });
    assertThat(inspectionRow(inspection)).containsEntry("status", "LOCKED");
  }

  @Test
  void 항목_없이_혼자_잠근_점검도_하자_기록_없음_확인_요청을_연다() throws Exception {
    UUID inspection = soloLockedWith(0);

    invite(null).andExpect(status().isOk());

    assertThat(singleRequest()).containsEntry("inspection_id", inspection);
    assertThat(inspectionRow(inspection)).containsEntry("lock_reason", "SOLO");
  }

  private UUID soloLockedWith(int count) throws Exception {
    UUID inspection =
        created(
            mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "start")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_IN\"}")));
    for (int i = 0; i < count; i++) {
      created(
          mvc.perform(
              post("/api/inspections/{id}/items", inspection)
                  .with(loginAs(tenant))
                  .header("Idempotency-Key", "i" + i)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      "{\"roomPartId\":\""
                          + part
                          + "\",\"description\":\"벽지 찢어짐\",\"uploadTickets\":[]}")));
    }
    mvc.perform(
            post("/api/inspections/{id}/request-confirm", inspection)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "request"))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/inspections/{id}/lock-alone", inspection)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "solo"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LOCKED"));
    return inspection;
  }

  private ResultActions invite(UUID inspectionRecord) throws Exception {
    String record =
        inspectionRecord == null
            ? "null"
            : "{\"kind\":\"INSPECTION\",\"id\":\"" + inspectionRecord + "\"}";
    return mvc.perform(
        post("/api/rooms/{id}/invite", room)
            .with(loginAs(tenant))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"phone\":\""
                    + newPhone()
                    + "\",\"consentVersion\":\""
                    + CURRENT
                    + "\",\"record\":"
                    + record
                    + "}"));
  }

  private Map<String, Object> singleRequest() {
    List<Map<String, Object>> rows = requests();
    assertThat(rows).hasSize(1);
    return rows.getFirst();
  }

  private List<Map<String, Object>> requests() {
    return jdbc.queryForList(
        "SELECT id, kind, inspection_id, requested_by_side, status"
            + " FROM state.response_request WHERE room_record_id = ?",
        room);
  }

  private List<Map<String, Object>> notices() {
    return jdbc.queryForList(
        "SELECT kind, response_request_id, link_id, recipient_party_id FROM state.notice"
            + " WHERE room_record_id = ? ORDER BY created_at, kind",
        room);
  }

  private Map<String, Object> inspectionRow(UUID inspection) {
    return jdbc.queryForMap("SELECT * FROM state.inspection WHERE id = ?", inspection);
  }

  /** 항목마다 상태와 도장(확인된 판). */
  private List<Map<String, Object>> stamps(UUID inspection) {
    return jdbc.queryForList(
        "SELECT id, status, confirmed_version_id FROM state.inspection_item"
            + " WHERE inspection_id = ? ORDER BY id",
        inspection);
  }

  private long lockActions(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE inspection_id = ? AND type = 'LOCK'",
        Long.class,
        inspection);
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member (id, display_name, phone, phone_verified_at, status, created_at, version)
        VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        newPhone());
    return id;
  }

  private UUID seat(String side, UUID memberId, String seatStatus) {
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
        seatStatus,
        seatStatus);
    return id;
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
