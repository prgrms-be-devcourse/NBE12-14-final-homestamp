package com.chilsuitjo.back.repair.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 탈퇴 때 수리 건의 보인 시각 채우기({@link RepairWithdrawalService#markShownOnWithdrawal}, #561·#569)를 진짜 DB와
 * pipeline으로 본다. 수리 건은 API로 등록해 {@code first_shown_at}이 실제 등록 규칙대로 비거나 채워지게 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairWithdrawalServiceTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RepairWithdrawalService service;
  @Autowired private PlatformTransactionManager transactionManager;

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

  @Test
  void 상대가_그만둔_동안_탈퇴자가_등록한_건만_탈퇴_시각으로_채운다() throws Exception {
    UUID before = register(tenant, "중단 전");
    Instant shownBefore = firstShownAt(before);
    stopSharing(PartySide.LANDLORD);
    UUID during = register(tenant, "상대 중단 중");
    UUID counterpartOwn = register(landlord, "그만둔 사람의 나만 보는 기록");
    assertThat(firstShownAt(during)).isNull();
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    int marked = inTransaction(() -> service.markShownOnWithdrawal(room, PartySide.TENANT, at));

    assertThat(marked).isEqualTo(1);
    assertThat(firstShownAt(during)).isEqualTo(at);
    // 이미 보인 건은 처음 시각 그대로, 상대 측 건은 건드리지 않는다
    assertThat(firstShownAt(before)).isEqualTo(shownBefore);
    assertThat(firstShownAt(counterpartOwn)).isNull();
  }

  @Test
  void 탈퇴자_자신이_그만둔_뒤에_등록한_건은_채우지_않는다() throws Exception {
    stopSharing(PartySide.LANDLORD);
    UUID during = register(tenant, "상대 중단 중");
    stopSharing(PartySide.TENANT);
    UUID ownStop = register(tenant, "내가 그만둔 뒤");
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    int marked = inTransaction(() -> service.markShownOnWithdrawal(room, PartySide.TENANT, at));

    assertThat(marked).isEqualTo(1);
    assertThat(firstShownAt(during)).isEqualTo(at);
    assertThat(firstShownAt(ownStop)).isNull();
  }

  @Test
  void 상대가_그만두지_않았으면_보인_적_없는_건도_그대로_둔다() throws Exception {
    // 탈퇴자 자신이 그만둔 뒤 남긴 건(나만 보는 기록)은 (라)대로 지우는 쪽이라 채우지 않는다
    stopSharing(PartySide.TENANT);
    UUID own = register(tenant, "내가 그만둔 뒤");

    int marked =
        inTransaction(() -> service.markShownOnWithdrawal(room, PartySide.TENANT, Instant.now()));

    assertThat(marked).isZero();
    assertThat(firstShownAt(own)).isNull();
  }

  @Test
  void 상대가_이미_탈퇴했으면_아무것도_하지_않는다() throws Exception {
    stopSharing(PartySide.LANDLORD);
    UUID during = register(tenant, "상대 중단 중");
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    int marked =
        inTransaction(() -> service.markShownOnWithdrawal(room, PartySide.TENANT, Instant.now()));

    assertThat(marked).isZero();
    assertThat(firstShownAt(during)).isNull();
  }

  @Test
  void 탈퇴_트랜잭션_밖에서_부르면_거절한다() {
    assertThatThrownBy(() -> service.markShownOnWithdrawal(room, PartySide.TENANT, Instant.now()))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  // ---- 준비물 ----

  private <T> T inTransaction(java.util.function.Supplier<T> work) {
    return new TransactionTemplate(transactionManager).execute(status -> work.get());
  }

  /** 이 측이 지금 공유를 그만둔다. 앞에서 남긴 기록은 모두 이 시각 전이다. */
  private void stopSharing(PartySide side) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = ?",
        room,
        side.name());
  }

  private Instant firstShownAt(UUID caseId) {
    Timestamp value =
        jdbc.queryForObject(
            "SELECT first_shown_at FROM state.repair_case WHERE id = ?", Timestamp.class, caseId);
    return value == null ? null : value.toInstant();
  }

  private UUID register(UUID who, String title) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(who))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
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

  /** 기본 목록(V7)에서 복사된 "방 › 천장". */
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
