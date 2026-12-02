package com.chilsuitjo.back.respond;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.service.PaymentReader;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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

/**
 * 홈 1단계(06 4-2 {@code GET /api/me/home}, #369)를 실제 API·DB로 본다. 요청은 실제 수리 등록이 연다(기다림 서비스 jpa). 오래 멈춘
 * 건은 서버 시계를 옮겨 만든다.
 */
@Import({TestcontainersConfiguration.class, HomeApiTest.TestClock.class})
@SpringBootTest(
    properties = {
      "test.notification.wait-service=jpa",
      "spring.jpa.properties.hibernate.generate_statistics=true"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HomeApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private EntityManagerFactory emf;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MutableClock clock;
  @Autowired private PaymentReader payments;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

  @BeforeEach
  void setUp() {
    clock.reset();
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    tenant = member();
    landlord = member();
    room = room("LIVING", tenant, landlord);
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mvc.perform(get("/api/me/home")).andExpect(status().isUnauthorized());
  }

  @Test
  void 세입자가_하자를_등록하면_집주인_홈의_내가_답할_것에_하자_확인이_오고_세입자에게는_없다() throws Exception {
    UUID caseId = register();
    String requestId =
        jdbc.queryForObject(
            "SELECT id::text FROM state.response_request WHERE repair_case_id = ? AND kind = 'DEFECT_CONFIRM'",
            String.class,
            caseId);

    home(landlord)
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        // 화면이 이 줄을 그린 뒤 requests/shown에 넣는 요청 ID(06 4-1·4-2, #471)
        .andExpect(jsonPath("$.toAnswer[0].requestId").value(requestId))
        .andExpect(jsonPath("$.toAnswer[0].roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.toAnswer[0].kind").value("DEFECT_CONFIRM"))
        .andExpect(jsonPath("$.toAnswer[0].target.kind").value("REPAIR_CASE"))
        .andExpect(jsonPath("$.toAnswer[0].target.id").value(caseId.toString()))
        // 대상이 진행 기록이 아니면 상위 기록은 없다
        .andExpect(jsonPath("$.toAnswer[0].parent").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.toAnswer[0].status").value("WAITING"))
        .andExpect(jsonPath("$.toAnswer[0].openedAt").exists())
        .andExpect(jsonPath("$.stale", hasSize(0)))
        .andExpect(jsonPath("$.rooms.items[0].id").value(room.toString()))
        // 처리 완료·종료 확인 대기 수리 건이 없으면 돈이 남은 건은 빈 배열이다
        .andExpect(jsonPath("$.moneyLeft", hasSize(0)));
    home(tenant).andExpect(jsonPath("$.toAnswer", hasSize(0)));
    // 알림도 대상이 수리 건이면 상위 기록이 없다(지금처럼 대상 상세로, #801)
    notifications(landlord)
        .andExpect(jsonPath("$[0].target.kind").value("REPAIR_CASE"))
        .andExpect(jsonPath("$[0].parent").value(nullValue()));
  }

  @Test
  void 바뀐_상황_확인은_대상이_진행_기록이고_상위_수리_건을_함께_준다() throws Exception {
    UUID caseId = register();
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "ack-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    act(caseId, tenant, "start").andExpect(status().isOk());
    String note =
        mvc.perform(
                post("/api/repair-cases/{id}/progress-notes", caseId)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "note-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"text\":\"배관을 바꿨어요\",\"asksCheck\":true}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString()
            .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");

    // 진행 기록 ID는 그대로 대상이고(답은 이 ID로), 화면이 갈 곳은 상위 수리 건이다(#510)
    home(landlord)
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        .andExpect(jsonPath("$.toAnswer[0].kind").value("SITUATION_CHECK"))
        .andExpect(jsonPath("$.toAnswer[0].target.kind").value("PROGRESS_NOTE"))
        .andExpect(jsonPath("$.toAnswer[0].target.id").value(note))
        .andExpect(jsonPath("$.toAnswer[0].parent.kind").value("REPAIR_CASE"))
        .andExpect(jsonPath("$.toAnswer[0].parent.id").value(caseId.toString()));
    // 같은 요청의 응답 필요 알림도 같은 상위 수리 건을 준다(알림에서 눌러도 같은 상세로, #801)
    notifications(landlord)
        .andExpect(jsonPath("$[?(@.target.kind == 'PROGRESS_NOTE')]", hasSize(1)))
        .andExpect(jsonPath("$[?(@.target.kind == 'PROGRESS_NOTE')].target.id").value(note))
        .andExpect(
            jsonPath("$[?(@.target.kind == 'PROGRESS_NOTE')].parent.kind").value("REPAIR_CASE"))
        .andExpect(
            jsonPath("$[?(@.target.kind == 'PROGRESS_NOTE')].parent.id").value(caseId.toString()));
  }

  @Test
  void 금액_확인은_대상이_지불이고_상위_수리_건을_함께_준다() throws Exception {
    UUID caseId = register();
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "ack-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    String payment =
        mvc.perform(
                post("/api/repair-cases/{id}/payments", caseId)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "pay-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"payer\":{\"kind\":\"TENANT\"},\"payee\":{\"kind\":\"VENDOR\"},"
                            + "\"amount\":82000,\"paidOn\":\"2026-11-27\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString()
            .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");

    // 지불 ID는 그대로 대상이고(답은 이 ID로), 화면이 갈 곳은 지불 칸이 있는 수리 상세다(#510)
    home(landlord)
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        .andExpect(jsonPath("$.toAnswer[0].kind").value("AMOUNT_CONFIRM"))
        .andExpect(jsonPath("$.toAnswer[0].target.kind").value("PAYMENT"))
        .andExpect(jsonPath("$.toAnswer[0].target.id").value(payment))
        .andExpect(jsonPath("$.toAnswer[0].parent.kind").value("REPAIR_CASE"))
        .andExpect(jsonPath("$.toAnswer[0].parent.id").value(caseId.toString()));
    // 금액 확인 알림도 같은 상위 수리 건을 준다(#801)
    notifications(landlord)
        .andExpect(jsonPath("$[?(@.target.kind == 'PAYMENT')]", hasSize(1)))
        .andExpect(jsonPath("$[?(@.target.kind == 'PAYMENT')].target.id").value(payment))
        .andExpect(jsonPath("$[?(@.target.kind == 'PAYMENT')].parent.kind").value("REPAIR_CASE"))
        .andExpect(jsonPath("$[?(@.target.kind == 'PAYMENT')].parent.id").value(caseId.toString()));
    // 다른 호실 ID로는 그 지불의 수리 건을 찾지 않는다(호실 안의 지불만)
    assertThat(payments.repairCaseOf(UUID.randomUUID(), UUID.fromString(payment))).isEmpty();
    assertThat(payments.repairCaseOf(room, UUID.fromString(payment))).contains(caseId);
  }

  @Test
  void 여러_호실의_요청을_오래된_것부터_모으고_정산_완료_호실은_뺀다() throws Exception {
    register();
    clock.advance(Duration.ofMinutes(5));
    UUID second = room("LIVING", tenant, landlord);
    UUID secondCase = register(second);
    UUID settled = room("LIVING", tenant, landlord);
    register(settled);
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        settled);

    home(landlord)
        .andExpect(jsonPath("$.toAnswer", hasSize(2)))
        .andExpect(jsonPath("$.toAnswer[0].roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.toAnswer[1].roomRecordId").value(second.toString()))
        .andExpect(jsonPath("$.toAnswer[1].target.id").value(secondCase.toString()));
  }

  @Test
  void 공유_중단이_살아_있는_호실은_거주_종료_요청만_담는다() throws Exception {
    register();
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(clock.instant()),
        room);
    // 공유 중단 뒤에 열린 거주 종료 요청: 그만둔 사람도 남은 사람도 다시 공유하지 않고 답한다(03 B 예외)
    UUID endRequest = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.response_request
          (id, room_record_id, kind, requested_by_side, status, created_at, version)
        VALUES (?, ?, 'END_REQUEST', 'TENANT', 'WAITING', ?, 0)
        """,
        endRequest,
        room,
        Timestamp.from(clock.instant().plusSeconds(60)));

    home(landlord)
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        .andExpect(jsonPath("$.toAnswer[0].kind").value("END_REQUEST"))
        .andExpect(jsonPath("$.toAnswer[0].target.kind").value("ROOM_RECORD"))
        .andExpect(jsonPath("$.toAnswer[0].target.id").value(room.toString()));
  }

  @Test
  void 공유_중단_제한이_살아_있는_동안은_알림의_상위_기록을_비우고_다시_공유하면_준다() throws Exception {
    UUID caseId = register();
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "ack-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/repair-cases/{id}/payments", caseId)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "pay-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"payer\":{\"kind\":\"TENANT\"},\"payee\":{\"kind\":\"VENDOR\"},"
                        + "\"amount\":82000,\"paidOn\":\"2026-11-27\"}"))
        .andExpect(status().isCreated());
    String payments = "$[?(@.target.kind == 'PAYMENT')]";
    notifications(landlord).andExpect(jsonPath(payments + ".parent.id").value(caseId.toString()));

    // 세입자가 공유를 그만두면(누가 그만뒀든 제한) 알림 줄은 남고 상위 기록만 비워 지금처럼 경과로 간다(#801)
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(clock.instant()),
        room);
    notifications(landlord)
        .andExpect(jsonPath(payments, hasSize(1)))
        .andExpect(
            jsonPath(payments + ".parent").value(org.hamcrest.Matchers.contains(nullValue())));

    // 다시 공유하면 제한이 풀려 다시 상위 수리 건을 준다
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', sharing_stopped_at = NULL"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        room);
    notifications(landlord).andExpect(jsonPath(payments + ".parent.id").value(caseId.toString()));
  }

  @Test
  void 거주_중인_호실의_처리_중인_건이_오래_멈추면_오래_멈춘_건에_나오고_거주_종료_호실은_보지_않는다() throws Exception {
    UUID caseId = register();
    act(caseId, tenant, "start").andExpect(status().isOk());
    clock.advance(Duration.ofDays(14).plusMinutes(1));

    home(tenant)
        .andExpect(jsonPath("$.stale", hasSize(1)))
        .andExpect(jsonPath("$.stale[0].roomRecordId").value(room.toString()))
        .andExpect(jsonPath("$.stale[0].repairCaseId").value(caseId.toString()))
        .andExpect(jsonPath("$.stale[0].reason").value("IN_PROGRESS"))
        .andExpect(jsonPath("$.stale[0].title").value("천장 누수"))
        .andExpect(jsonPath("$.stale[0].lastActionAt").exists());

    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    home(tenant).andExpect(jsonPath("$.stale", hasSize(0)));
  }

  @Test
  void 호실이_21개여도_첫_쪽_밖_호실의_요청까지_담고_rooms는_첫_쪽_20개다() throws Exception {
    // 가장 먼저 만든 호실(목록은 새것부터라 21번째)에 요청을 연다
    register();
    for (int i = 0; i < 20; i++) {
      clock.advance(Duration.ofSeconds(1));
      room("LIVING", tenant, landlord);
    }

    home(landlord)
        .andExpect(jsonPath("$.rooms.items", hasSize(20)))
        .andExpect(jsonPath("$.rooms.nextCursor").exists())
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        .andExpect(jsonPath("$.toAnswer[0].roomRecordId").value(room.toString()));
  }

  @Test
  void 거주_종료_호실의_요청과_미확인_기한은_그대로_담긴다() throws Exception {
    UUID caseId = register();
    Instant due = clock.instant().plus(Duration.ofHours(24));
    jdbc.update(
        "UPDATE state.response_request SET status = 'UNCONFIRMED', unconfirmed_due_at = ?,"
            + " solo_reason = 'UNCONFIRMED' WHERE repair_case_id = ?",
        Timestamp.from(due),
        caseId);
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    home(landlord)
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        .andExpect(jsonPath("$.toAnswer[0].status").value("UNCONFIRMED"))
        .andExpect(jsonPath("$.toAnswer[0].dueAt").exists());
  }

  @Test
  void 당사자가_아닌_호실의_요청은_보이지_않는다() throws Exception {
    register();
    UUID stranger = member();

    home(stranger)
        .andExpect(jsonPath("$.toAnswer", hasSize(0)))
        .andExpect(jsonPath("$.stale", hasSize(0)))
        .andExpect(jsonPath("$.rooms.items", hasSize(0)));
  }

  // ---- 돕는 것 ----

  @Test
  void 처리_완료된_수리_건의_수리비가_미정이면_양쪽_홈의_돈이_남은_건에_금액_없이_나온다() throws Exception {
    UUID caseId = register();
    repairStatus(caseId, "DONE");

    for (UUID who : List.of(tenant, landlord)) {
      home(who)
          .andExpect(jsonPath("$.moneyLeft", hasSize(1)))
          .andExpect(jsonPath("$.moneyLeft[0].roomRecordId").value(room.toString()))
          .andExpect(jsonPath("$.moneyLeft[0].repairCaseId").value(caseId.toString()))
          .andExpect(jsonPath("$.moneyLeft[0].reason").value("UNDECIDED"))
          .andExpect(jsonPath("$.moneyLeft[0].transfer").value(nullValue()));
    }
  }

  @Test
  void 종료_확인_대기인_건도_담고_시작_전_건은_담지_않는다() throws Exception {
    UUID closing = register();
    repairStatus(closing, "CLOSE_WAIT");
    register();

    home(landlord)
        .andExpect(jsonPath("$.moneyLeft", hasSize(1)))
        .andExpect(jsonPath("$.moneyLeft[0].repairCaseId").value(closing.toString()));
  }

  @Test
  void 거주_종료_호실은_담고_정산_완료_호실은_빼며_호실은_rooms와_같은_순이다() throws Exception {
    UUID first = register();
    repairStatus(first, "DONE");
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    clock.advance(Duration.ofMinutes(5));
    UUID newer = room("LIVING", tenant, landlord);
    UUID newerCase = register(newer);
    repairStatus(newerCase, "DONE");
    UUID settled = room("LIVING", tenant, landlord);
    repairStatus(register(settled), "DONE");
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        settled);

    // 호실 순서는 rooms와 같다(호실 ID 역순). 시험의 호실 ID는 무작위라 rooms가 준 순서로 견준다
    String body = home(landlord).andReturn().getResponse().getContentAsString();
    List<String> roomOrder = JsonPath.read(body, "$.rooms.items[*].id");
    List<String> moneyRooms = JsonPath.read(body, "$.moneyLeft[*].roomRecordId");
    List<String> moneyCases = JsonPath.read(body, "$.moneyLeft[*].repairCaseId");
    assertThat(moneyRooms)
        .containsExactlyElementsOf(
            roomOrder.stream().filter(id -> !id.equals(settled.toString())).toList());
    assertThat(moneyCases)
        .containsExactlyElementsOf(
            moneyRooms.stream()
                .map(id -> id.equals(room.toString()) ? first.toString() : newerCase.toString())
                .toList());
  }

  @Test
  void 공유를_그만둔_사람은_그_시각의_종료_확인_대기로_담고_그_뒤_상태_행이_돌아가도_빠지지_않는다() throws Exception {
    // 공유 중단은 그만둔 사람만 막는다(RoomSeats.sharingStoppedFor). 남은 상대가 행동하면 상태 행은 그 뒤에도 바뀐다.
    // 그래서 asOf 호실은 상태 행으로 미리 거르지 않는다(HomeService). 이 우회를 지우면 이 시험이 실패한다
    UUID caseId = register();
    act(caseId, tenant, "start").andExpect(status().isOk());
    act(caseId, tenant, "request-close").andExpect(status().isOk());
    clock.advance(Duration.ofMinutes(1));
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(clock.instant()),
        room);
    clock.advance(Duration.ofMinutes(1));
    mvc.perform(
            post("/api/repair-cases/{id}/not-yet", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "not-yet-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"아직 새요\"}"))
        .andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.repair_case WHERE id = ?", String.class, caseId))
        .isEqualTo("IN_PROGRESS");

    home(tenant)
        .andExpect(jsonPath("$.moneyLeft", hasSize(1)))
        .andExpect(jsonPath("$.moneyLeft[0].repairCaseId").value(caseId.toString()))
        .andExpect(jsonPath("$.moneyLeft[0].reason").value("UNDECIDED"));
    // 남은 상대는 제한이 없어 지금 상태 행(처리 중)으로 본다
    home(landlord).andExpect(jsonPath("$.moneyLeft", hasSize(0)));
  }

  @Test
  void 당사자가_아닌_호실의_돈이_남은_건은_보이지_않는다() throws Exception {
    repairStatus(register(), "DONE");

    home(member()).andExpect(jsonPath("$.moneyLeft", hasSize(0)));
  }

  /**
   * #679: 호실이 늘어도 요청·오래 멈춘 건 후보는 한 번씩 읽는다. 후보 상태 수리 건이 없는 호실은 repair를 부르지 않는다. 후보가 있는 호실은 지금도 호실마다
   * {@code stale}·{@code moneyLeft}를 부르고(수리 쪽 묶어 읽기는 다음 일), Hibernate 경유 문장만 센다.
   */
  @Test
  void 호실이_늘어도_오래_멈춘_건_후보가_없으면_홈의_조회_수는_늘지_않는다() throws Exception {
    UUID owner = member();
    Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
    long[] perRequest = new long[2];
    int[] sizes = {1, 10};
    for (int s = 0; s < sizes.length; s++) {
      while (jdbc.queryForObject(
              "SELECT count(*) FROM state.party WHERE member_id = ?", Integer.class, owner)
          < sizes[s]) {
        UUID other = member();
        UUID added = room("LIVING", other, owner);
        tenant = other;
        register(added);
      }
      home(owner);
      statistics.clear();
      home(owner)
          .andExpect(jsonPath("$.toAnswer", hasSize(sizes[s])))
          .andExpect(jsonPath("$.moneyLeft", hasSize(0)));
      perRequest[s] = statistics.getPrepareStatementCount();
    }
    assertThat(perRequest[1]).isEqualTo(perRequest[0]);
  }

  @Test
  void 시작_전에_보충을_요청받은_건도_오래_멈추면_오래_멈춘_건에_나온다() throws Exception {
    UUID caseId = register();
    mvc.perform(
            post("/api/repair-cases/{id}/respond", caseId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "more-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"NEED_MORE\",\"reason\":\"사진이 흐려요\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
    clock.advance(Duration.ofDays(14).plusMinutes(1));

    home(tenant)
        .andExpect(jsonPath("$.stale", hasSize(1)))
        .andExpect(jsonPath("$.stale[0].repairCaseId").value(caseId.toString()))
        .andExpect(jsonPath("$.stale[0].reason").value("NEED_MORE"));
  }

  @Test
  void 호실마다_내_측이_달라도_그_호실에서_내가_답할_요청만_담는다() throws Exception {
    // 같은 회원이 이 호실에서는 세입자, 다른 호실에서는 집주인이다
    UUID otherTenant = member();
    UUID owned = room("LIVING", otherTenant, tenant);
    register(); // 세입자(tenant)가 보낸 하자 확인 → 이 호실 집주인이 답함
    UUID me = tenant;
    tenant = otherTenant;
    UUID ownedCase = register(owned); // 다른 세입자가 보낸 하자 확인 → 내가(집주인) 답함
    tenant = me;

    home(me)
        .andExpect(jsonPath("$.toAnswer", hasSize(1)))
        .andExpect(jsonPath("$.toAnswer[0].roomRecordId").value(owned.toString()))
        .andExpect(jsonPath("$.toAnswer[0].target.id").value(ownedCase.toString()));
    home(landlord).andExpect(jsonPath("$.toAnswer", hasSize(1)));
  }

  private ResultActions notifications(UUID member) throws Exception {
    return mvc.perform(get("/api/me/notifications").with(loginAs(member)))
        .andExpect(status().isOk());
  }

  private ResultActions home(UUID member) throws Exception {
    return mvc.perform(get("/api/me/home").with(loginAs(member))).andExpect(status().isOk());
  }

  private UUID register() throws Exception {
    return register(room);
  }

  private UUID register(UUID roomId) throws Exception {
    UUID partId = part(roomId);
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", roomId)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + partId
                            + "\",\"title\":\"천장 누수\",\"uploadTickets\":[\""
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

  private void repairStatus(UUID caseId, String status) {
    // 처리 완료는 누가 닫았는지(closed_by)가 함께 있어야 한다(V1 CHECK)
    jdbc.update(
        "UPDATE state.repair_case SET status = ?,"
            + " closed_by = CASE WHEN ? = 'DONE' THEN 'BOTH' END WHERE id = ?",
        status,
        status,
        caseId);
  }

  private UUID room(String status, UUID tenantMember, UUID landlordMember) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '홈 호실', ?, 'TENANT', ?, 0)
        """,
        id,
        status,
        Timestamp.from(clock.instant()));
    seat(id, PartySide.TENANT, tenantMember);
    seat(id, PartySide.LANDLORD, landlordMember);
    return id;
  }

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

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', false, CURRENT_TIMESTAMP, 0)",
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

  /** 서버 시각. 실제 시각에 옮긴 만큼을 더한 흐르는 시계다. 테스트마다 0으로 되돌린다. */
  static class MutableClock extends Clock {

    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);

    void reset() {
      offset.set(Duration.ZERO);
    }

    void advance(Duration duration) {
      offset.updateAndGet(current -> current.plus(duration));
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.now().plus(offset.get());
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class TestClock {

    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock();
    }
  }
}
