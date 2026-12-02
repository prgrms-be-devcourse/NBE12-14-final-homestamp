package com.chilsuitjo.back.download.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.StatementCounter;
import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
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
 * 내려받기 최소판({@code GET /api/rooms/{id}/download}, 06 DL-1·3-12·S-19, #246). 응답의 {@code record}를 화면이
 * 그대로 {@code 기록.json}으로 저장하고, 사진은 {@code photoBatches}의 묶음마다 주소를 받아 ZIP에 넣는다(03 6-3 "가져가기").
 *
 * <p>주소 받기(묶음별 원본 5분 주소, DL-1b의 다시 받기)는 photo 쪽 {@code POST /api/photos/view-urls}({@code variant:
 * ORIGINAL})가 맡아(#246) 여기서는 묶음 나누기까지만 본다. 테스트마다 새 호실을 만들어 섞이지 않게 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoomDownloadApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private EntityManagerFactory emf;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = insertRoom();
    tenant = member();
    landlord = member();
    part = part();
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
  }

  // ---- DL-1a 기록.json ----

  @Test
  void DL_1a_기록에는_내가_볼_수_있는_행동이_시각_순으로_들어간다() throws Exception {
    UUID caseId = register(1);
    respond(caseId, landlord, "NEED_MORE", "사진이 흐려요").andExpect(status().isOk());
    supplement(caseId, tenant, "다시 찍었어요").andExpect(status().isOk());

    String body =
        download(tenant).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    List<String> types = JsonPath.read(body, "$.record.actions[*].type");
    assertThat(types).containsExactly("REGISTER", "RESPOND_DEFECT", "SUPPLEMENT");
    List<String> sides = JsonPath.read(body, "$.record.actions[*].side");
    assertThat(sides).containsExactly("TENANT", "LANDLORD", "TENANT");
    List<String> at = JsonPath.read(body, "$.record.actions[*].at");
    assertThat(at).isSortedAccordingTo((a, b) -> Instant.parse(a).compareTo(Instant.parse(b)));
    List<String> targets = JsonPath.read(body, "$.record.actions[*].target.id");
    assertThat(targets).containsOnly(caseId.toString());
    assertThat((String) JsonPath.read(body, "$.record.actions[1].reason")).isEqualTo("사진이 흐려요");
    assertThat((String) JsonPath.read(body, "$.record.mySide")).isEqualTo("TENANT");
    assertThat((String) JsonPath.read(body, "$.record.notice")).isEqualTo("서비스에 남긴 기록의 사본");
    assertThat((String) JsonPath.read(body, "$.record.exportedAt")).isNotBlank();
  }

  @Test
  void DL_1a_기록에는_행동_번호와_해시와_회원_식별값과_서버_내부_값을_넣지_않는다() throws Exception {
    // 03 3-1 817줄: 행동 번호·해시는 화면·내려받기 어디에도 내보내지 않는다(불변식 18의 번호 틈)
    UUID caseId = register(1);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());

    ResultActions result = download(tenant).andExpect(status().isOk());
    for (int i = 0; i < 2; i++) {
      String action = "$.record.actions[" + i + "].";
      for (String hidden :
          List.of(
              "roomSeq",
              "room_seq",
              "prevHash",
              "hash",
              "contentDigest",
              "actorKey",
              "actorMemberId",
              "idempotencyKey",
              "requestId",
              "seenVersionNo")) {
        result.andExpect(jsonPath(action + hidden).doesNotExist());
      }
    }
    // 삭제 기록도 넣지 않는다(DL-1a)
    result.andExpect(jsonPath("$.record.deletions").doesNotExist());
  }

  @Test
  void DL_1a_사진마다_지문값이_있고_행동의_지문값과_사진_목록의_지문값이_같다() throws Exception {
    UUID caseId = register(3);

    String body =
        download(tenant).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    List<Map<String, Object>> onAction = JsonPath.read(body, "$.record.actions[0].photos");
    List<Map<String, Object>> photos = JsonPath.read(body, "$.record.photos");
    assertThat(onAction).hasSize(3);
    assertThat(photos).hasSize(3);
    for (Map<String, Object> photo : photos) {
      assertThat((String) photo.get("sha256")).matches("[0-9a-f]{64}");
      assertThat(photo.get("file")).isEqualTo("사진/" + photo.get("photoId") + ".jpg");
      assertThat(photo.get("uploadedBy")).isEqualTo("TENANT");
      assertThat(photo.get("erased")).isNull();
    }
    // 행동에 남은 지문값(05 2-3 "사진 지문은 행동 payload에")과 사진 목록의 지문값이 사진마다 같다
    for (Map<String, Object> ref : onAction) {
      Map<String, Object> photo =
          photos.stream()
              .filter(p -> p.get("photoId").equals(ref.get("photoId")))
              .findFirst()
              .orElseThrow();
      assertThat(ref.get("sha256")).isEqualTo(photo.get("sha256"));
      assertThat(ref.get("file")).isEqualTo(photo.get("file"));
    }
    List<String> targetIds = JsonPath.read(body, "$.record.photos[*].target.id");
    assertThat(targetIds).containsOnly(caseId.toString());
  }

  @Test
  void 기준_측이_공유를_그만둔_뒤_상대가_보낸_확인_요청으로_작성_중_항목과_사진이_드러나지_않는다() throws Exception {
    // #352 · 06 INSP-1f · 불변식 18: 점검 상세(InspectionSight)와 같게 그만둔 시각에 작성 중이던 항목은 보이지 않는다
    draftHiddenThenCounterpartRequests();

    String theirs = body(download(landlord).andExpect(status().isOk()));
    List<String> landlordSees = JsonPath.read(theirs, "$.record.actions[*].type");
    // 퇴거 점검 시작은 같은 요청에서 정산을 연다(#320). 그만두기 전 행동이라 보인다
    assertThat(landlordSees)
        .containsExactly("START_INSPECTION", "OPEN_SETTLEMENT", "REQUEST_INSPECTION_CONFIRM");
    assertThat((Integer) JsonPath.read(theirs, "$.photoCount")).isZero();

    // 기준 측은 자기 항목과 사진을 그대로 본다
    String mine = body(download(tenant).andExpect(status().isOk()));
    List<String> tenantSees = JsonPath.read(mine, "$.record.actions[*].type");
    assertThat(tenantSees).containsExactly("START_INSPECTION", "OPEN_SETTLEMENT", "ADD_ITEM");
    assertThat((Integer) JsonPath.read(mine, "$.photoCount")).isEqualTo(1);
  }

  @Test
  void 공유를_그만둔_뒤_상대가_남긴_행동은_그만둔_쪽_내려받기에_들어가지_않는다() throws Exception {
    // 불변식 18 · 03 6-6 9번: 그만둔 시각 뒤의 상대 행동은 보는 사람에게 보이지 않는다. 내가 남긴 행동은 늘 보인다
    UUID caseId = register(1);
    Timestamp stoppedAt =
        jdbc.queryForObject(
            "SELECT created_at FROM state.repair_case WHERE id = ?", Timestamp.class, caseId);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        stoppedAt,
        room);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());

    String mine = body(download(tenant).andExpect(status().isOk()));
    List<String> tenantSees = JsonPath.read(mine, "$.record.actions[*].type");
    assertThat(tenantSees).containsExactly("REGISTER");

    // 남은 쪽은 자기가 남긴 답을 본다
    String theirs = body(download(landlord).andExpect(status().isOk()));
    List<String> landlordSees = JsonPath.read(theirs, "$.record.actions[*].type");
    assertThat(landlordSees).containsExactly("REGISTER", "RESPOND_DEFECT");
  }

  @Test
  void 공유를_그만둔_뒤_내가_등록한_하자와_사진은_상대_내려받기에_들어가지_않는다() throws Exception {
    // 세입자가 공유를 그만둔 뒤 등록한 하자는 나만 보는 기록이다(03 불변식 18)
    UUID before = register(1);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED',"
            + " sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        room);
    UUID after = register(2);

    String theirs = body(download(landlord).andExpect(status().isOk()));
    List<String> landlordTargets = JsonPath.read(theirs, "$.record.actions[*].target.id");
    assertThat(landlordTargets).containsOnly(before.toString());
    List<String> landlordPhotoTargets = JsonPath.read(theirs, "$.record.photos[*].target.id");
    assertThat(landlordPhotoTargets).containsOnly(before.toString());
    assertThat((Integer) JsonPath.read(theirs, "$.photoCount")).isEqualTo(1);

    String mine = body(download(tenant).andExpect(status().isOk()));
    List<String> tenantTargets = JsonPath.read(mine, "$.record.actions[*].target.id");
    assertThat(tenantTargets).contains(before.toString(), after.toString());
    assertThat((Integer) JsonPath.read(mine, "$.photoCount")).isEqualTo(3);
  }

  @Test
  void 공유를_그만둔_상대가_탈퇴해도_그만둔_동안_남긴_기록은_들어가지_않는다() throws Exception {
    // 03 6-4: 중단 동안 탈퇴자가 남긴 기록은 상대가 본 적이 없어 숨기고 지운다. CONS-3q의 "풀린다"는 할 수 있는 일이다(#274 리뷰)
    UUID caseId = register(1);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN', sharing_stopped_at ="
            + " (SELECT created_at FROM state.repair_case WHERE id = ?)"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        caseId,
        room);

    String mine = body(download(tenant).andExpect(status().isOk()));
    List<String> types = JsonPath.read(mine, "$.record.actions[*].type");
    assertThat(types).containsExactly("REGISTER");
  }

  @Test
  void 내가_공유를_그만둔_동안_상대가_남기고_탈퇴하면_그_기록은_공동_기록으로_들어간다() throws Exception {
    // 03 6-4·decisions 2026-11-30 (라): 지우는 것은 탈퇴자 자신이 그만둔 뒤의 기록뿐이다. 내가 그만둔 동안 상대가 남긴 기록은 남는다
    UUID caseId = register(1);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at ="
            + " (SELECT created_at FROM state.repair_case WHERE id = ?)"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        caseId,
        room);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    String mine = body(download(tenant).andExpect(status().isOk()));
    List<String> types = JsonPath.read(mine, "$.record.actions[*].type");
    assertThat(types).containsExactly("REGISTER", "RESPOND_DEFECT");
  }

  // ---- DL-1b 묶음 ----

  @Test
  void DL_1b_사진은_50장씩_묶음으로_나뉘고_묶음을_합치면_사진_목록과_같다() throws Exception {
    // 수리 건 하나에 10장까지라(06 REP-1) 6건 × 10장 = 60장
    for (int i = 0; i < 6; i++) {
      register(10);
    }

    String body = body(download(tenant).andExpect(status().isOk()));

    List<List<String>> batches = JsonPath.read(body, "$.photoBatches");
    assertThat(batches).hasSize(2);
    assertThat(batches.get(0)).hasSize(50);
    assertThat(batches.get(1)).hasSize(10);
    List<String> flattened = new ArrayList<>();
    batches.forEach(flattened::addAll);
    List<String> photoIds = JsonPath.read(body, "$.record.photos[*].photoId");
    assertThat(flattened).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(photoIds);
    assertThat((Integer) JsonPath.read(body, "$.photoCount")).isEqualTo(60);
  }

  @Test
  void 사진이_없으면_묶음도_없다() throws Exception {
    download(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.record.actions").isEmpty())
        .andExpect(jsonPath("$.record.photos").isEmpty())
        .andExpect(jsonPath("$.photoBatches").isEmpty())
        .andExpect(jsonPath("$.photoCount").value(0));
  }

  // ---- 받을 수 있는 사람(03 3장 권한 표 "내려받기", 6-3 "그동안") ----

  @Test
  void 정산이_끝난_호실도_내려받을_수_있다() throws Exception {
    // 03 6-3: 보관 기간 동안 양측 읽기 전용, 내려받기 가능
    register(1);
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    download(landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.record.roomStatus").value("SETTLED"))
        .andExpect(jsonPath("$.record.actions.length()").value(1));
  }

  @Test
  void 공유를_그만둔_사람도_내려받을_수_있다() throws Exception {
    // 03 B 공유 그만두기: 그만둔 사람은 기존 기록 보기·내려받기를 계속한다
    register(1);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = CURRENT_TIMESTAMP"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    download(landlord).andExpect(status().isOk());
  }

  @Test
  void 없는_호실이나_그_호실_당사자가_아니면_NOT_FOUND() throws Exception {
    register(1);

    mvc.perform(get("/api/rooms/{id}/download", UUID.randomUUID()).with(loginAs(tenant)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    download(member())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void 로그인하지_않으면_LOGIN_REQUIRED() throws Exception {
    // 링크 열람자는 내려받을 수 없다(03 3장 권한 표 "내려받기" 링크 열람 ✕)
    mvc.perform(get("/api/rooms/{id}/download", room))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("LOGIN_REQUIRED"));
  }

  // ---- 확인 전 고친 내용(03 G "상태와 함께 따로 담는다") ----

  @Test
  void 확인_전_고친_내용은_상태와_함께_따로_담기고_확인되면_빠진다() throws Exception {
    UUID caseId = register(1);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk()); // 도장
    UUID waiting = correct(caseId, tenant, "title", "천장 물샘", "오타");
    UUID rejected = correct(caseId, tenant, "description", "물이 새요", "더 정확하게");
    respondCorrection(rejected, landlord, "DISPUTE", "물은 안 새요").andExpect(status().isOk());

    String mine = body(download(tenant).andExpect(status().isOk()));
    List<String> ids = JsonPath.read(mine, "$.record.pendingCorrections[*].id");
    assertThat(ids).containsExactly(waiting.toString(), rejected.toString());
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[0].status"))
        .isEqualTo("WAITING");
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[0].field"))
        .isEqualTo("title");
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[0].newValue"))
        .isEqualTo("천장 물샘");
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[0].requestedBy"))
        .isEqualTo("TENANT");
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[0].target.id"))
        .isEqualTo(caseId.toString());
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[1].status"))
        .isEqualTo("REJECTED");
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[1].answer"))
        .isEqualTo("DISPUTE");
    assertThat((String) JsonPath.read(mine, "$.record.pendingCorrections[1].answerReason"))
        .isEqualTo("물은 안 새요");

    respondCorrection(waiting, landlord, "ACK", null).andExpect(status().isOk());
    List<String> after =
        JsonPath.read(
            body(download(landlord).andExpect(status().isOk())),
            "$.record.pendingCorrections[*].id");
    assertThat(after).containsExactly(rejected.toString());
  }

  @Tag("invariant-18")
  @Test
  void 공유를_그만둔_뒤의_상대_응답은_확인_전_고친_내용에_보이지_않는다() throws Exception {
    UUID caseId = register(1);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());
    UUID mine = correct(caseId, tenant, "title", "천장 물샘", "오타");
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(Instant.now()),
        room);
    respondCorrection(mine, landlord, "ACK", null).andExpect(status().isOk());

    // 세입자에게는 그만둔 시각 기준으로 아직 기다림이다(수리 건 상세와 같음, 03 6-6 9번)
    String tenantSees = body(download(tenant).andExpect(status().isOk()));
    assertThat((String) JsonPath.read(tenantSees, "$.record.pendingCorrections[0].id"))
        .isEqualTo(mine.toString());
    assertThat((String) JsonPath.read(tenantSees, "$.record.pendingCorrections[0].status"))
        .isEqualTo("WAITING");
    // 자기 응답을 본 집주인에게는 확인돼 빠진다
    List<String> landlordSees =
        JsonPath.read(
            body(download(landlord).andExpect(status().isOk())), "$.record.pendingCorrections");
    assertThat(landlordSees).isEmpty();
  }

  @Tag("invariant-18")
  @Test
  void 공유를_그만둬_닫힌_고친_내용은_그만둔_시각의_모습으로_남는다() throws Exception {
    // 03 G: 공유 그만두기로 응답 요청이 닫히면 고친 내용도 "공유 중단으로 닫힘". 그 시각에는 확인 전이었다
    UUID caseId = register(1);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());
    UUID mine = correct(caseId, tenant, "title", "천장 물샘", "오타");
    Timestamp stoppedAt = Timestamp.from(Instant.now());
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        stoppedAt,
        room);
    // 공유 중단 처리(CONS-3)가 아직 없어 닫는 일을 직접 한다
    jdbc.update(
        "UPDATE state.correction_request SET status = 'CLOSED', closed_reason = 'SHARING_STOPPED',"
            + " closed_at = ? WHERE id = ?",
        stoppedAt,
        mine);

    String tenantSees = body(download(tenant).andExpect(status().isOk()));
    assertThat((String) JsonPath.read(tenantSees, "$.record.pendingCorrections[0].id"))
        .isEqualTo(mine.toString());
    assertThat((String) JsonPath.read(tenantSees, "$.record.pendingCorrections[0].status"))
        .isEqualTo("WAITING");
  }

  /** 수리 건과 고친 내용이 늘어도 내려받기의 조회 수는 그대로다(#836: 기록마다, 고친 내용마다 따로 읽었다). */
  @Test
  void 수리_건과_고친_내용이_늘어도_내려받기의_조회_수는_늘지_않는다() throws Exception {
    pendingCorrectionOnNewCase();
    long one = StatementCounter.count(emf, () -> download(tenant).andExpect(status().isOk()));

    for (int i = 0; i < 3; i++) {
      pendingCorrectionOnNewCase();
    }
    long four = StatementCounter.count(emf, () -> download(tenant).andExpect(status().isOk()));

    assertThat(four).isEqualTo(one);
    List<String> statuses =
        JsonPath.read(
            body(download(tenant).andExpect(status().isOk())),
            "$.record.pendingCorrections[*].status");
    assertThat(statuses).containsExactly("REJECTED", "REJECTED", "REJECTED", "REJECTED");
  }

  /** 하자를 등록해 도장을 찍고 제목을 고쳐 이견을 받은 수리 건(확인 전 고친 내용 하나). */
  private void pendingCorrectionOnNewCase() throws Exception {
    UUID caseId = register(1);
    respond(caseId, landlord, "ACK", null).andExpect(status().isOk());
    UUID id = correct(caseId, tenant, "title", "천장 물샘", "오타");
    respondCorrection(id, landlord, "DISPUTE", "물은 안 새요").andExpect(status().isOk());
  }

  /** 도장 뒤 수리 건 칸 하나를 고치고 고친 내용 ID를 돌려준다. */
  private UUID correct(UUID caseId, UUID memberId, String field, String value, String reason)
      throws Exception {
    String json =
        "{\"targetKind\":\"REPAIR_CASE\",\"targetId\":\""
            + caseId
            + "\",\"changes\":[{\"field\":\""
            + field
            + "\",\"newValue\":\""
            + value
            + "\"}],\"reason\":\""
            + reason
            + "\"}";
    String body =
        body(
            mvc.perform(
                    post("/api/corrections")
                        .with(loginAs(memberId))
                        .header("Idempotency-Key", "cor-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("REQUESTED")));
    return UUID.fromString(JsonPath.read(body, "$.correctionIds[0]"));
  }

  private ResultActions respondCorrection(
      UUID correctionId, UUID memberId, String answer, String reason) throws Exception {
    return mvc.perform(
        post("/api/corrections/{id}/respond", correctionId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", "cr-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"answer\":\""
                    + answer
                    + "\",\"seenVersionNo\":1"
                    + (reason == null ? "" : ",\"reason\":\"" + reason + "\"")
                    + "}"));
  }

  // ---- 준비물 ----

  private ResultActions download(UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}/download", room).with(loginAs(memberId)));
  }

  /**
   * #352 재현: 세입자(기준 측)가 퇴거 점검을 시작해 사진 1장 항목을 더하고 공유를 그만둔 뒤, 7일이 지나 집주인이 직접 확인 요청을 보낸다(06 INSP-1f).
   * 시작 시각은 점검 행만 옮겨 작성 중 기간을 지난 것으로 한다. 행동 기록 시각은 그대로라 항목은 공유 중단 전, 확인 요청은 뒤다.
   */
  private void draftHiddenThenCounterpartRequests() throws Exception {
    String started =
        mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "start-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_OUT\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID inspection = UUID.fromString(started.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    mvc.perform(
            post("/api/inspections/{id}/items", inspection)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "item-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"description\":\"벽지 찢어짐\",\"uploadTickets\":[\""
                        + UUID.randomUUID()
                        + "\"]}"))
        .andExpect(status().isCreated());
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(Instant.now()),
        room);
    jdbc.update(
        "UPDATE state.inspection SET created_at = created_at - INTERVAL '8 days' WHERE id = ?",
        inspection);
    mvc.perform(
            post("/api/inspections/{id}/request-confirm", inspection)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "req-" + UUID.randomUUID()))
        .andExpect(status().isOk());
  }

  private static String body(ResultActions result) throws Exception {
    return result.andReturn().getResponse().getContentAsString();
  }

  /** 세입자가 사진 {@code photos}장으로 하자를 등록하고 수리 건 ID를 돌려준다. */
  private UUID register(int photos) throws Exception {
    StringBuilder tickets = new StringBuilder();
    for (int i = 0; i < photos; i++) {
      tickets.append(i == 0 ? "" : ",").append('"').append(UUID.randomUUID()).append('"');
    }
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
                            + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                            + "\"uploadTickets\":["
                            + tickets
                            + "]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions respond(UUID caseId, UUID memberId, String answer, String reason)
      throws Exception {
    String json =
        "{\"answer\":\""
            + answer
            + "\""
            + (reason == null ? "" : ",\"reason\":\"" + reason + "\"")
            + ",\"seenVersionNo\":1}";
    return mvc.perform(
        post("/api/repair-cases/{id}/respond", caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", "res-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json));
  }

  private ResultActions supplement(UUID caseId, UUID memberId, String description)
      throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/supplement", caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", "sup-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"description\":\"" + description + "\"}"));
  }

  private UUID insertRoom() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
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

  /** 기본 목록(V7)에서 복사된 "방 › 천장". 공유를 그만둔 뒤 하자 등록은 보이는 부위로 판단해(#183) 템플릿을 가리킨다. */
  private UUID part() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        id,
        room);
    return id;
  }
}
