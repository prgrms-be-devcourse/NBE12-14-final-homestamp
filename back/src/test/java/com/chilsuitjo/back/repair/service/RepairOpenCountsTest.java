package com.chilsuitjo.back.repair.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.repair.rule.RepairStatus;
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
 * 탈퇴 전 안내의 진행 중인 수리 건 수({@link RepairListService#openCounts}, KEEP-4e, #461·#552)를 진짜 DB와
 * pipeline으로 본다. 수는 늘 목록({@link RepairListService#list})에 보이는 건 가운데 {@code DONE}이 아닌 줄의 수와 같아야 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairOpenCountsTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RepairListService service;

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
    part = part(room);
    seat(room, PartySide.TENANT, tenant);
    seat(room, PartySide.LANDLORD, landlord);
  }

  @Test
  void 처리_완료만_빼고_시작_전_처리_중_종료_확인_대기를_센다() throws Exception {
    register(room, part, tenant, "시작 전");
    UUID started = register(room, part, tenant, "처리 중");
    act(started, tenant, "start").andExpect(status().isOk());
    UUID waiting = register(room, part, tenant, "종료 확인 대기");
    act(waiting, tenant, "start").andExpect(status().isOk());
    act(waiting, tenant, "request-close").andExpect(status().isOk());
    UUID done = register(room, part, tenant, "처리 완료");
    act(done, tenant, "start").andExpect(status().isOk());
    act(done, tenant, "request-close").andExpect(status().isOk());
    act(done, landlord, "confirm-close").andExpect(status().isOk());

    assertThat(service.openCounts(List.of(room), tenant)).containsExactly(Map.entry(room, 3));
    assertThat(service.openCounts(List.of(room), landlord)).containsExactly(Map.entry(room, 3));
    assertSameAsList(tenant);
    assertSameAsList(landlord);
  }

  @Test
  void 공유를_그만둔_뒤_상대가_등록한_건은_그만둔_사람의_수에서_빠진다() throws Exception {
    register(room, part, tenant, "천장 누수");
    stopSharing(PartySide.TENANT);
    register(room, part, landlord, "보일러 고장");

    assertThat(service.openCounts(List.of(room), tenant)).containsExactly(Map.entry(room, 1));
    // 남은 쪽은 자기가 등록한 건이 보인다
    assertThat(service.openCounts(List.of(room), landlord)).containsExactly(Map.entry(room, 2));
    assertSameAsList(tenant);
    assertSameAsList(landlord);
  }

  @Test
  void 공유를_그만둔_뒤_상대가_끝낸_건은_보이는_상태대로_센다() throws Exception {
    UUID caseId = register(room, part, tenant, "천장 누수");
    act(caseId, tenant, "start").andExpect(status().isOk());
    act(caseId, tenant, "request-close").andExpect(status().isOk());
    stopSharing(PartySide.TENANT);
    act(caseId, landlord, "confirm-close").andExpect(status().isOk());
    assertThat(statusOf(caseId)).isEqualTo(RepairStatus.DONE.name());

    // 그만둔 사람에게는 그 시각의 종료 확인 대기로 보여 진행 중으로 센다(행 값 DONE으로 세지 않음)
    assertThat(service.openCounts(List.of(room), tenant)).containsExactly(Map.entry(room, 1));
    // 남은 쪽은 자기 확인이 보여 처리 완료다
    assertThat(service.openCounts(List.of(room), landlord)).containsExactly(Map.entry(room, 0));
    assertSameAsList(tenant);
    assertSameAsList(landlord);
  }

  @Test
  void 호실마다_나눠_세고_0건_호실도_넣고_같은_호실은_한_번만_넣는다() throws Exception {
    UUID other = insertRoom();
    UUID otherPart = part(other);
    seat(other, PartySide.TENANT, tenant);
    seat(other, PartySide.LANDLORD, landlord);
    UUID empty = insertRoom();
    seat(empty, PartySide.TENANT, tenant);
    register(room, part, tenant, "천장 누수");
    register(other, otherPart, tenant, "보일러 고장");
    register(other, otherPart, tenant, "창문 깨짐");

    assertThat(service.openCounts(List.of(other, room, empty, room), tenant))
        .containsExactly(Map.entry(other, 2), Map.entry(room, 1), Map.entry(empty, 0));
  }

  @Test
  void 빈_목록이면_빈_결과다() {
    assertThat(service.openCounts(List.of(), tenant)).isEmpty();
  }

  @Test
  void 당사자가_아닌_호실이_섞이면_NOT_FOUND다() {
    UUID stranger = insertRoom();

    assertThatThrownBy(() -> service.openCounts(List.of(room, stranger), tenant))
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  // ---- 준비물 ----

  /** 목록에 보이는 건 가운데 처리 완료가 아닌 줄의 수와 같다. */
  private void assertSameAsList(UUID memberId) {
    long fromList =
        service.list(room, memberId, null, RepairListService.MAX_SIZE).items().stream()
            .filter(item -> item.status() != RepairStatus.DONE)
            .count();
    assertThat(service.openCounts(List.of(room), memberId).get(room)).isEqualTo((int) fromList);
  }

  /** 이 측이 지금 공유를 그만둔다. 앞에서 남긴 기록은 모두 이 시각 전이다. */
  private void stopSharing(PartySide side) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = ?",
        room,
        side.name());
  }

  private String statusOf(UUID caseId) {
    return jdbc.queryForObject(
        "SELECT status FROM state.repair_case WHERE id = ?", String.class, caseId);
  }

  private UUID register(UUID roomId, UUID partId, UUID who, String title) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", roomId)
                    .with(loginAs(who))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + partId
                            + "\",\"title\":\""
                            + title
                            + "\",\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions act(UUID caseId, UUID who, String action) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/" + action, caseId)
            .with(loginAs(who))
            .header("Idempotency-Key", action + "-" + UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}"));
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

  private void seat(UUID roomId, PartySide side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        roomId,
        side.name(),
        memberId);
  }

  /** 기본 목록(V7)에서 복사된 "방 › 천장". */
  private UUID part(UUID roomId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        id,
        roomId);
    return id;
  }
}
