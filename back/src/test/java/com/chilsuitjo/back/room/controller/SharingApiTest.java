package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.UUID;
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
 * 06 4-3 {@code POST /api/rooms/{id}/stop-sharing}·{@code GET .../resume-sharing/preview}·{@code
 * POST .../resume-sharing}(CONS-3)과 호실 상세 {@code availableActions}의 {@code stop-sharing}·{@code
 * resume-sharing}. 저장 경로의 세부(닫는 요청·다시 공유 때 여는 요청·미리보기 세는 법)는 {@code SharingStopFlowTest}가 본다. 여기서는
 * 입구의 모양(본문·멱등 헤더·오류 코드)과 버튼이 실제 요청과 같은 판단인지만 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SharingApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private UUID room;
  private UUID tenant;
  private UUID landlord;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    tenant = member();
    landlord = member();
  }

  @Test
  void 연결된_두_사람에게는_공유_그만두기_버튼만_있다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");

    detail(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.availableActions", hasItem("stop-sharing")))
        .andExpect(jsonPath("$.availableActions", not(hasItem("resume-sharing"))));
  }

  @Test
  void 상대_자리가_비어_있으면_공유_그만두기_버튼이_없고_요청도_INVALID_STATE다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", null, "EMPTY");

    detail(tenant).andExpect(jsonPath("$.availableActions", not(hasItem("stop-sharing"))));
    stop(tenant, key()).andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
  }

  @Test
  void CONS_3_그만두면_내_자리가_공유_중단이고_같은_키로_다시_오면_같은_모양에_재실행_헤더가_붙는다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");
    String key = key();

    stop(tenant, key)
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(RoomPartController.REPLAYED))
        .andExpect(jsonPath("$.roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.myStatus").value("SHARING_STOPPED"))
        .andExpect(jsonPath("$.sharingStoppedAt").isNotEmpty());
    stop(tenant, key)
        .andExpect(status().isOk())
        .andExpect(header().string(RoomPartController.REPLAYED, "true"))
        .andExpect(jsonPath("$.myStatus").value("SHARING_STOPPED"));

    // 그만둔 사람은 다시 공유하기만, 남은 사람은 여전히 그만둘 수 있다(상대 공유 중단도 보여 줄 상대)
    detail(tenant)
        .andExpect(jsonPath("$.availableActions", hasItem("resume-sharing")))
        .andExpect(jsonPath("$.availableActions", not(hasItem("stop-sharing"))));
    detail(landlord)
        .andExpect(jsonPath("$.availableActions", hasItem("stop-sharing")))
        .andExpect(jsonPath("$.availableActions", not(hasItem("resume-sharing"))));
  }

  @Test
  void CONS_3h_미리보기의_recordCount로_다시_공유하면_연결됨으로_돌아간다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");
    stop(tenant, key()).andExpect(status().isOk());

    preview(tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.since").isNotEmpty())
        .andExpect(jsonPath("$.recordCount").value(0))
        .andExpect(jsonPath("$.settled").value(false));
    resume(tenant, key(), "{\"consentVersion\":\"" + shareConsent + "\",\"seenRecordCount\":0}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.myStatus").value("CONNECTED"))
        .andExpect(jsonPath("$.sharingStoppedAt").value(nullValue()));

    detail(tenant).andExpect(jsonPath("$.availableActions", hasItem("stop-sharing")));
  }

  @Test
  void 다시_공유의_본문_오류는_06의_코드로_거절한다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");
    stop(tenant, key()).andExpect(status().isOk());

    resume(tenant, key(), null)
        .andExpect(jsonPath("$.code").value(ErrorCode.CONSENT_REQUIRED.name()));
    resume(tenant, key(), "{\"consentVersion\":\"" + shareConsent + "\"}")
        .andExpect(jsonPath("$.code").value(ErrorCode.VALIDATION_FAILED.name()));
    resume(tenant, key(), "{\"consentVersion\":\"" + shareConsent + "\",\"seenRecordCount\":3}")
        .andExpect(jsonPath("$.code").value(ErrorCode.VERSION_CONFLICT.name()));
  }

  @Test
  void 공유_중이면_미리보기와_다시_공유가_INVALID_STATE다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");

    preview(tenant).andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
    resume(tenant, key(), "{\"consentVersion\":\"" + shareConsent + "\",\"seenRecordCount\":0}")
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
  }

  @Test
  void 남의_호실은_NOT_FOUND다() throws Exception {
    seat("TENANT", tenant, "CONNECTED");
    seat("LANDLORD", landlord, "CONNECTED");
    UUID stranger = member();

    stop(stranger, key()).andExpect(status().isNotFound());
    preview(stranger).andExpect(status().isNotFound());
  }

  private ResultActions detail(UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}", room).with(loginAs(memberId)));
  }

  private ResultActions stop(UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/stop-sharing", room)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key));
  }

  private ResultActions preview(UUID memberId) throws Exception {
    return mvc.perform(get("/api/rooms/{id}/resume-sharing/preview", room).with(loginAs(memberId)));
  }

  private ResultActions resume(UUID memberId, String key, String body) throws Exception {
    var request =
        post("/api/rooms/{id}/resume-sharing", room)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key);
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return mvc.perform(request);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void seat(String side, UUID memberId, String status) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP END,
          CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId,
        status,
        status);
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
