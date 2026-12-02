package com.chilsuitjo.back.inspection.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import java.sql.Date;
import java.time.LocalDate;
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
 * 06 4-7 {@code POST /api/inspections/{id}/part-photos}(03 H "부위 사진")를 보안·pipeline·진짜 행동 기록 저장까지 띄워
 * 본다. 사진은 가짜 사진 창구({@code FakePhotoService})가 받는다. 테스트마다 새 호실을 만들어 섞이지 않게 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspectionPartPhotoApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = room();
    tenant = member();
    landlord = member();
    part = part();
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
  }

  @Test
  void 부위_사진을_남기면_상태는_그대로이고_행동에_부위와_메모가_남는다() throws Exception {
    UUID inspection = start(tenant);

    addPartPhotos(tenant, inspection, "p1", part, "  거실 바닥 전체  ", tickets(2))
        .andExpect(status().isNoContent());

    Map<String, Object> action =
        jdbc.queryForMap(
            "SELECT * FROM record.action WHERE inspection_id = ? AND type = 'ADD_PART_PHOTO'",
            inspection);
    assertThat(action).containsEntry("actor_side", "TENANT");
    assertThat(action.get("payload").toString())
        .contains("\"roomPartId\": \"" + part + "\"")
        .contains("\"description\": \"거실 바닥 전체\"")
        .contains("\"photos\"");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.inspection WHERE id = ?", String.class, inspection))
        .isEqualTo("DRAFT");
    // 하자 주장이 아니라 확인 요청을 열지 않는다(03 H "부위 사진")
    assertThat(
            waits.statusOf(
                RequestTarget.of(TargetKind.INSPECTION, inspection),
                RequestKind.INSPECTION_CONFIRM,
                PartySide.TENANT))
        .isEmpty();

    detail(tenant, inspection)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(0)))
        .andExpect(jsonPath("$.partPhotos", hasSize(1)))
        .andExpect(jsonPath("$.partPhotos[0].roomPartId").value(part.toString()))
        .andExpect(jsonPath("$.partPhotos[0].partName").value("천장"))
        .andExpect(jsonPath("$.partPhotos[0].addedBy").value("TENANT"))
        .andExpect(jsonPath("$.partPhotos[0].description").value("거실 바닥 전체"))
        .andExpect(jsonPath("$.partPhotos[0].photos", hasSize(2)));
  }

  @Test
  void 작성_중_기준_측의_부위_사진은_확인_요청_때부터_상대에게_보인다() throws Exception {
    UUID inspection = start(tenant);
    addPartPhotos(tenant, inspection, "p1", part, null, tickets(1))
        .andExpect(status().isNoContent());

    detail(landlord, inspection).andExpect(jsonPath("$.partPhotos", hasSize(0)));

    requestConfirm(tenant, inspection).andExpect(status().isOk());

    detail(landlord, inspection)
        .andExpect(jsonPath("$.partPhotos", hasSize(1)))
        .andExpect(jsonPath("$.partPhotos[0].description").doesNotExist())
        .andExpect(jsonPath("$.partPhotos[0].photos", hasSize(1)));
  }

  @Test
  void 상대가_작성_중에_남긴_부위_사진은_바로_기준_측에게_보인다() throws Exception {
    UUID inspection = start(tenant);

    addPartPhotos(landlord, inspection, "p1", part, "현관 쪽", tickets(1))
        .andExpect(status().isNoContent());

    detail(tenant, inspection)
        .andExpect(jsonPath("$.partPhotos", hasSize(1)))
        .andExpect(jsonPath("$.partPhotos[0].addedBy").value("LANDLORD"));
  }

  @Test
  void 남길_때마다_한_묶음이고_남긴_순서다() throws Exception {
    UUID inspection = start(tenant);
    UUID other = part();
    addPartPhotos(tenant, inspection, "p1", part, "첫째", tickets(1));
    addPartPhotos(tenant, inspection, "p2", other, "둘째", tickets(2));
    addPartPhotos(tenant, inspection, "p3", part, "셋째", tickets(1));

    detail(tenant, inspection)
        .andExpect(jsonPath("$.partPhotos", hasSize(3)))
        .andExpect(jsonPath("$.partPhotos[0].description").value("첫째"))
        .andExpect(jsonPath("$.partPhotos[0].photos", hasSize(1)))
        .andExpect(jsonPath("$.partPhotos[1].roomPartId").value(other.toString()))
        .andExpect(jsonPath("$.partPhotos[1].photos", hasSize(2)))
        .andExpect(jsonPath("$.partPhotos[2].description").value("셋째"))
        .andExpect(jsonPath("$.partPhotos[2].photos", hasSize(1)));
  }

  @Test
  void 점검이_있으면_누구든_상세에_부위_사진_버튼이_있다() throws Exception {
    UUID inspection = start(tenant);

    detail(tenant, inspection).andExpect(jsonPath("$.availableActions", hasItem("part-photos")));
    detail(landlord, inspection).andExpect(jsonPath("$.availableActions", hasItem("part-photos")));
  }

  @Test
  void 같은_키로_다시_보내면_새로_남기지_않는다() throws Exception {
    UUID inspection = start(tenant);
    String tickets = tickets(1);
    addPartPhotos(tenant, inspection, "same", part, null, tickets)
        .andExpect(status().isNoContent());

    addPartPhotos(tenant, inspection, "same", part, null, tickets)
        .andExpect(status().isNoContent())
        .andExpect(header().string(InspectionController.REPLAYED, "true"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE inspection_id = ? AND type ="
                    + " 'ADD_PART_PHOTO'",
                Long.class,
                inspection))
        .isEqualTo(1);
  }

  @Test
  void 사진이_없거나_열_장을_넘으면_거절한다() throws Exception {
    UUID inspection = start(tenant);

    addPartPhotos(tenant, inspection, "none", part, null, "[]")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    addPartPhotos(tenant, inspection, "many", part, null, tickets(11))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void 숨긴_부위에는_남기지_못한다() throws Exception {
    UUID inspection = start(tenant);
    jdbc.update("UPDATE state.room_part SET hidden_at = CURRENT_TIMESTAMP WHERE id = ?", part);

    addPartPhotos(tenant, inspection, "p1", part, null, tickets(1))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void 메모에_주민등록번호_형태가_있으면_막는다() throws Exception {
    UUID inspection = start(tenant);

    addPartPhotos(tenant, inspection, "p1", part, "900101-1234567", tickets(1))
        .andExpect(jsonPath("$.code").value("RESIDENT_ID_BLOCKED"));
  }

  @Test
  void 당사자가_아니면_없는_점검이다() throws Exception {
    UUID inspection = start(tenant);

    addPartPhotos(member(), inspection, "p1", part, null, tickets(1))
        .andExpect(status().isNotFound());
  }

  private UUID start(UUID member) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(member))
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_IN\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions addPartPhotos(
      UUID member,
      UUID inspection,
      String key,
      UUID roomPart,
      String description,
      String ticketsJson)
      throws Exception {
    return mvc.perform(
        post("/api/inspections/{id}/part-photos", inspection)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"roomPartId\":\""
                    + roomPart
                    + "\""
                    + (description == null ? "" : ",\"description\":\"" + description + "\"")
                    + ",\"uploadTickets\":"
                    + ticketsJson
                    + "}"));
  }

  private ResultActions detail(UUID member, UUID inspection) throws Exception {
    return mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(member)));
  }

  private ResultActions requestConfirm(UUID member, UUID inspection) throws Exception {
    return mvc.perform(
        post("/api/inspections/{id}/request-confirm", inspection)
            .with(loginAs(member))
            .header("Idempotency-Key", UUID.randomUUID().toString()));
  }

  private static String tickets(int count) {
    StringBuilder json = new StringBuilder("[");
    for (int i = 0; i < count; i++) {
      json.append(i == 0 ? "" : ",").append('"').append(UUID.randomUUID()).append('"');
    }
    return json.append(']').toString();
  }

  private UUID room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', ?, 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        Date.valueOf(LocalDate.parse("2026-03-01")));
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

  private void seat(PartySide side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side.name(),
        memberId);
  }

  private UUID part() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, (SELECT id FROM state.part_template ORDER BY sort_order LIMIT 1), '안방', '천장', 0,
               CURRENT_TIMESTAMP, 0
        """,
        id,
        room);
    return id;
  }
}
