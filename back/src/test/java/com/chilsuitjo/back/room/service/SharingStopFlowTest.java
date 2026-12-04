package com.chilsuitjo.back.room.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.CorrectionAwaitingConfirm;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.service.CorrectionsAwaitingConfirm;
import com.chilsuitjo.back.notification.service.InspectionsAwaitingReshare;
import com.chilsuitjo.back.notification.service.UnconfirmedWorker;
import com.chilsuitjo.back.payment.dto.PayeeRequest;
import com.chilsuitjo.back.payment.dto.PayerRequest;
import com.chilsuitjo.back.payment.dto.PaymentCreateRequest;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.room.dto.ResumeSharingPreview;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공유 그만두기·다시 공유하기 저장 경로(06 CONS-3, #314 A, #370 ①②③)를 실제 DB 응답 요청({@code JpaWaitService})으로 띄운다.
 * HTTP 입구는 아직 없어 {@link SharingService}를 직접 부르고, 결과는 수리 건 상세 API로 본다.
 */
@Import({TestcontainersConfiguration.class, SharingStopFlowTest.TestClock.class})
@SpringBootTest(
    properties = {
      "test.notification.wait-service=jpa",
      "app.wait.unconfirmed-worker.kinds=INSPECTION_CONFIRM"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SharingStopFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SharingService sharing;
  @Autowired private CorrectionsAwaitingConfirm correctionsAwaiting;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private PaymentService payments;
  @Autowired private RoomAccessService access;
  @Autowired private RoomWithdrawalService withdrawals;
  @Autowired private com.chilsuitjo.back.room.service.RoomQueryService roomQueries;
  @Autowired private UnconfirmedWorker unconfirmedWorker;
  @MockitoSpyBean private InspectionsAwaitingReshare inspectionsAwaiting;
  @Autowired private PinnableClock clock;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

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
  }

  @AfterEach
  void releaseClock() {
    clock.release();
  }

  /** 평소에는 서버 시계 그대로이고, 시험에서 멈출 수 있는 시계(#799). */
  static final class PinnableClock extends Clock {
    private final AtomicReference<Instant> pinned = new AtomicReference<>();

    void pin(Instant instant) {
      pinned.set(instant);
    }

    void release() {
      pinned.set(null);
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
      Instant now = pinned.get();
      return now == null ? Instant.now() : now;
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class TestClock {
    @Bean
    @Primary
    PinnableClock pinnableClock() {
      return new PinnableClock();
    }
  }

  @Test
  void 그만두기_직후_같은_벽시계_시각에_남긴_상대_행동은_그만둔_사람에게_보이지_않는다() throws Exception {
    // #799·#314: 같은 마이크로초에 이어진 행동도 공유 중단 시각보다 늦게 남는다(09 3-1 순서 8)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    Instant wall = Instant.now().truncatedTo(ChronoUnit.MICROS);

    clock.pin(wall);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    noteProgress(caseId, "물이 더 새요");

    assertProgressHiddenFromStopped(caseId);
  }

  @Test
  void 그만둔_뒤_시계가_뒤로_가도_상대_행동은_그만둔_사람에게_보이지_않는다() throws Exception {
    // #799·#314: 다른 앱의 시계가 늦어도(블루/그린 두 앱, NTP) 시각 순서는 커밋 순서(room_seq)와 같다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    Instant wall = Instant.now().truncatedTo(ChronoUnit.MICROS);

    clock.pin(wall);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    clock.pin(wall.minusSeconds(5));
    noteProgress(caseId, "물이 더 새요");

    assertProgressHiddenFromStopped(caseId);
  }

  private void assertProgressHiddenFromStopped(UUID caseId) throws Exception {
    Instant stoppedAt =
        ((Timestamp) seat(PartySide.LANDLORD).get("sharing_stopped_at")).toInstant();
    Instant noteAt = actionAt("NOTE_PROGRESS").toInstant();
    assertThat(actionAt("STOP_SHARING").toInstant()).isEqualTo(stoppedAt);
    assertThat(noteAt).isEqualTo(stoppedAt.plus(1, ChronoUnit.MICROS));
    detail(caseId, landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.progressNotes").isEmpty());
    detail(caseId, tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.progressNotes.length()").value(1));
  }

  @Test
  void 그만두면_자리와_닫힌_요청이_행동과_같은_시각이고_두_사람의_상세에서_공유_중단으로_닫혀_보인다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    act(caseId, tenant, "start").andExpect(status().isOk());
    act(caseId, tenant, "request-close").andExpect(status().isOk());

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    // ① 자리·요청 닫힘·행동 기록이 같은 requestContext.at()
    Timestamp actionAt = actionAt("STOP_SHARING");
    Map<String, Object> seat = seat(PartySide.LANDLORD);
    assertThat(seat).containsEntry("status", "SHARING_STOPPED");
    assertThat(seat.get("sharing_stopped_at")).isEqualTo(actionAt);
    assertThat(requests(caseId))
        .extracting(
            row -> row.get("kind"), row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactlyInAnyOrder(
            tuple("DEFECT_CONFIRM", "CLOSED", "SHARING_STOPPED"),
            tuple("CLOSE_CONFIRM", "CLOSED", "SHARING_STOPPED"));
    assertThat(requests(caseId))
        .allSatisfy(row -> assertThat(row.get("closed_at")).isEqualTo(actionAt));

    // ③ 그만둔 사람과 남은 사람 모두 종료 확인이 CLOSED·SHARING_STOPPED이고 closedAt == asOf(#383)
    String at = actionAt.toInstant().toString();
    for (UUID viewer : List.of(landlord, tenant)) {
      detail(caseId, viewer)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.asOf").value(at))
          .andExpect(jsonPath("$.closeRequest.status").value("CLOSED"))
          .andExpect(jsonPath("$.closeRequest.closedReason").value("SHARING_STOPPED"))
          .andExpect(jsonPath("$.closeRequest.closedAt").value(at));
    }

    // 결과 알림은 그만둔 사람에게, 상대 알림은 연결된 상대에게(03 B·6-2, #314 7308035785)
    // 그만두기 전 세입자의 수리 시작은 집주인에게 알려 줌으로 이미 갔다(REPAIR_STARTED, #G1)
    assertThat(topics(landlord)).containsExactlyInAnyOrder("REPAIR_STARTED", "SHARING_STOPPED");
    assertThat(topics(tenant)).containsExactly("COUNTERPART_SHARING_STOPPED");
  }

  @Test
  void 기다리던_거주_종료_요청은_공유를_그만둬도_닫히지_않고_전달_이력과_기한도_그대로다() throws Exception {
    // 03 B·CONS-3n: 유효한 거주 종료 요청과 기존 전달 이력·기한은 유지
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    mvc.perform(
            post("/api/rooms/{id}/move-out", room)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "move-" + UUID.randomUUID()))
        .andExpect(status().isOk());
    // 이미 전달돼 기다림과 재통지 기한이 걸린 요청으로 만든다
    jdbc.update(
        "UPDATE state.response_request"
            + " SET first_notified_at = now() - interval '1 hour',"
            + " renotify_due_at = now() + interval '2 days'"
            + " WHERE room_record_id = ? AND kind = 'END_REQUEST'",
        room);
    Map<String, Object> before = endRequest();

    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThat(endRequest())
        .containsEntry("status", "WAITING")
        .containsEntry("first_notified_at", before.get("first_notified_at"))
        .containsEntry("renotify_due_at", before.get("renotify_due_at"));
    assertThat(before.get("first_notified_at")).isNotNull();
    assertThat(before.get("renotify_due_at")).isNotNull();
  }

  @Test
  void 보여_줄_상대가_없으면_공유를_그만둘_수_없고_아무것도_남지_않는다() {
    // 상대 자리가 비어 있음·탈퇴면 INVALID_STATE(#698 D 리뷰 2번·B 리뷰, 03 L)
    connected(PartySide.TENANT, tenant);
    emptySeat(PartySide.LANDLORD);
    assertStopRefused();

    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    assertStopRefused();
  }

  private void assertStopRefused() {
    assertThatThrownBy(() -> sharing.stop(room, tenant, "stop-" + UUID.randomUUID()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThat(seat(PartySide.TENANT))
        .containsEntry("status", "CONNECTED")
        .containsEntry("sharing_stopped_at", null);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'STOP_SHARING'",
                Integer.class,
                room))
        .isZero();
  }

  private Map<String, Object> endRequest() {
    return jdbc.queryForMap(
        "SELECT status, first_notified_at, renotify_due_at FROM state.response_request"
            + " WHERE room_record_id = ? AND kind = 'END_REQUEST'",
        room);
  }

  private void emptySeat(PartySide side) {
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, status, created_at, version)"
            + " VALUES (?, ?, ?, 'EMPTY', CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side.name());
  }

  @Test
  void 상대가_아직_초대됨이면_보낸_초대_링크가_공유_중단으로_닫힌다() {
    connected(PartySide.TENANT, tenant);
    UUID invitedSeat = invited(PartySide.LANDLORD);
    UUID link = inviteLink(invitedSeat, tenant);

    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT invalidated_reason, invalidated_at FROM state.link WHERE id = ?", link);
    assertThat(row).containsEntry("invalidated_reason", "SHARING_STOPPED");
    assertThat(row.get("invalidated_at")).isEqualTo(actionAt("STOP_SHARING"));
    assertThat(seat(PartySide.LANDLORD)).containsEntry("status", "INVITED");
  }

  @Test
  void 이미_그만둔_사람은_다시_그만둘_수_없다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThatThrownBy(() -> sharing.stop(room, tenant, "stop-" + UUID.randomUUID()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.SHARING_STOPPED));
  }

  @Test
  void 상대가_탈퇴해_제한이_풀린_공유_중단은_다시_그만두지_않는다() {
    // CONS-3p: pipeline은 막지 않지만 내 자리가 연결됨이 아니라 규칙이 막는다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    assertThatThrownBy(() -> sharing.stop(room, tenant, "stop-" + UUID.randomUUID()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
  }

  @Test
  void 같은_키로_다시_부르면_처음_결과이고_행동이_하나만_남는다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    String key = "stop-" + UUID.randomUUID();

    sharing.stop(room, tenant, key);
    assertThat(sharing.stop(room, tenant, key).replayed()).isTrue();

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'STOP_SHARING'",
                Integer.class,
                room))
        .isEqualTo(1);
  }

  @Test
  void 요청이_열려_있던_기록의_고친_내용은_공유_중단으로_닫히고_미확인은_남는다() {
    // 03 G, #370 Q4: 이번에 닫히는 확인 요청(기다림)의 기록만 닫는다(#698 D 리뷰 1번·B 답 7299894696)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID waiting = correction("WAITING");
    UUID unconfirmed = correction("UNCONFIRMED");
    UUID request = correctionRequest();

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    assertThat(
            jdbc.queryForMap(
                "SELECT status, closed_reason FROM state.response_request WHERE id = ?", request))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "SHARING_STOPPED");

    Map<String, Object> closed =
        jdbc.queryForMap(
            "SELECT status, closed_reason, closed_at FROM state.correction_request WHERE id = ?",
            waiting);
    assertThat(closed)
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "SHARING_STOPPED");
    assertThat(closed.get("closed_at")).isEqualTo(actionAt("STOP_SHARING"));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.correction_request WHERE id = ?",
                String.class,
                unconfirmed))
        .isEqualTo("UNCONFIRMED");
  }

  @Test
  void 요청_없이_남은_고친_내용은_둘_다_그만둬도_기다림이고_둘_다_다시_공유하면_요청_열기_대상이다() {
    // X(집주인) 그만둠 → Y(세입자)가 고침(요청 없음, decisions 2026-11-30 #569 ②) → Y도 그만둠(#698 D 리뷰 1번·B 답
    // 7299894696)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID unasked = correction("WAITING");

    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.correction_request WHERE id = ?", String.class, unasked))
        .isEqualTo("WAITING");

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, 0);
    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, 0);

    List<CorrectionAwaitingConfirm> awaiting =
        new TransactionTemplate(transactionManager).execute(status -> correctionsAwaiting.of(room));
    assertThat(awaiting)
        .extracting(CorrectionAwaitingConfirm::target, CorrectionAwaitingConfirm::baseSide)
        .containsExactly(tuple(RequestTarget.of(TargetKind.ROOM_RECORD, room), PartySide.TENANT));
  }

  // ---- 다시 공유하기 ----

  @Test
  void 다시_공유하면_연결됨이고_그만둔_시각이_비며_동의가_같이_남고_닫힌_것은_되살리지_않는다() {
    // CONS-3c, 06 4장 ⑤ "RESUME_SHARING, SHARE_CONSENT, 내 자리 연결됨 (S 비움)"
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID waiting = correction("WAITING");
    correctionRequest(); // 요청이 열려 있던 고친 내용이라 그만둘 때 닫힌다
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, 0);

    assertThat(seat(PartySide.TENANT))
        .containsEntry("status", "CONNECTED")
        .containsEntry("sharing_stopped_at", null);
    assertThat(
            jdbc.queryForObject(
                "SELECT payload->>'consentVersion' FROM record.action"
                    + " WHERE room_record_id = ? AND type = 'SHARE_CONSENT'",
                String.class,
                room))
        .isEqualTo(shareConsent);
    assertThat(actionAt("SHARE_CONSENT")).isEqualTo(actionAt("RESUME_SHARING"));
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM state.correction_request WHERE id = ?", String.class, waiting))
        .isEqualTo("CLOSED");
    // 다시 공유는 상대에게만 하루 묶음 알림(03 B "다시 공유하기")
    assertThat(topics(landlord))
        .containsExactlyInAnyOrder("COUNTERPART_SHARING_STOPPED", "COUNTERPART_SHARING_RESUMED");
    assertThat(topics(tenant)).containsExactly("SHARING_STOPPED");
  }

  @Test
  void 상대만_그만뒀으면_연결된_내가_다시_공유할_수_없다() {
    // CONS-3d
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, 0))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThat(seat(PartySide.LANDLORD)).containsEntry("status", "SHARING_STOPPED");
  }

  @Test
  void 상대가_탈퇴했으면_다시_공유할_수_없고_동의도_남지_않는다() {
    // CONS-3p: 함께 볼 상대가 없다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);

    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, 0))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThat(seat(PartySide.TENANT)).containsEntry("status", "SHARING_STOPPED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'SHARE_CONSENT'",
                Integer.class,
                room))
        .isZero();
  }

  @Test
  void 둘_다_그만뒀으면_한쪽만_다시_공유하고_상대는_공유_중단으로_남는다() {
    // CONS-3f
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, 0);

    assertThat(seat(PartySide.TENANT)).containsEntry("status", "CONNECTED");
    Map<String, Object> other = seat(PartySide.LANDLORD);
    assertThat(other).containsEntry("status", "SHARING_STOPPED");
    assertThat(other.get("sharing_stopped_at")).isNotNull();
  }

  @Test
  void 동의_판이_없으면_CONSENT_REQUIRED이고_지금_판이_아니면_VERSION_CONFLICT다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    assertThatThrownBy(() -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), " ", 0))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.CONSENT_REQUIRED));
    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), "old-version", 0))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));
    assertThat(seat(PartySide.TENANT)).containsEntry("status", "SHARING_STOPPED");
  }

  @Test
  void 정산_완료_뒤에도_다시_공유한다() {
    // CONS-3i: 보기만 하지만 다시 공유 행동은 남는다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, 0);

    assertThat(seat(PartySide.TENANT)).containsEntry("status", "CONNECTED");
  }

  @Test
  void 다시_공유를_같은_키로_다시_부르면_처음_결과이고_행동이_하나만_남는다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    String key = "resume-" + UUID.randomUUID();

    sharing.resume(room, tenant, key, shareConsent, 0);
    assertThat(sharing.resume(room, tenant, key, shareConsent, 0).replayed()).isTrue();

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'RESUME_SHARING'",
                Integer.class,
                room))
        .isEqualTo(1);
  }

  // ---- 다시 공유 미리보기 ----

  @Test
  void 미리보기는_그만둔_동안_내가_남긴_새_하자_진행_상황_사진을_센다() throws Exception {
    // CONS-3h, 03 6-2 "다시 공유할 때"
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID before = register();
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    register();
    noteProgress(before, "곰팡이가 번졌어요");

    ResumeSharingPreview preview = sharing.preview(room, tenant);

    assertThat(preview.since())
        .isEqualTo(((Timestamp) seat(PartySide.TENANT).get("sharing_stopped_at")).toInstant());
    assertThat(preview.newRepairCases()).isEqualTo(1);
    assertThat(preview.progressNotes()).isEqualTo(1);
    assertThat(preview.photos()).isEqualTo(1);
    assertThat(preview.recordCount()).isEqualTo(2);
    assertThat(preview.settled()).isFalse();

    sharing.resume(
        room, tenant, "resume-" + UUID.randomUUID(), shareConsent, preview.recordCount());
    assertThat(seat(PartySide.TENANT)).containsEntry("status", "CONNECTED");
  }

  @Test
  void 미리보기_뒤_기록이_늘면_다시_공유는_VERSION_CONFLICT이고_그대로_공유_중단이다() throws Exception {
    // CONS-3h
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    noteProgress(caseId, "하나");
    int seen = sharing.preview(room, tenant).recordCount();
    noteProgress(caseId, "둘");

    assertThatThrownBy(
            () -> sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, seen))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.VERSION_CONFLICT));
    assertThat(seat(PartySide.TENANT)).containsEntry("status", "SHARING_STOPPED");
    assertThat(sharing.preview(room, tenant).recordCount()).isEqualTo(seen + 1);
  }

  @Test
  void 다시_공유할_수_없는_사람의_미리보기는_다시_공유와_같은_오류다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID stranger = member();

    assertThatThrownBy(() -> sharing.preview(room, tenant))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThatThrownBy(() -> sharing.preview(room, stranger))
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
    assertThatThrownBy(() -> sharing.preview(room, tenant))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE));
  }

  @Test
  void 정산_완료_뒤_미리보기는_보기만_한다고_알린다() {
    // CONS-3i
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    assertThat(sharing.preview(room, tenant).settled()).isTrue();
  }

  // ---- 다시 공유 때 요청 열기(CONS-3m, #471 7298952277 4번) ----

  @Test
  void 그만둔_동안_요청_없이_남은_하자는_다시_공유하면_하자_확인_요청이_열린다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register(); // 상대가 그만둔 동안이라 기록만 남는다(CONS-3o)
    assertThat(requests(caseId)).isEmpty();

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(requests(caseId))
        .extracting(row -> row.get("kind"), row -> row.get("status"))
        .containsExactly(tuple("DEFECT_CONFIRM", "WAITING"));
    assertThat(
            jdbc.queryForObject(
                "SELECT requested_by_side FROM state.response_request WHERE repair_case_id = ?",
                String.class,
                caseId))
        .isEqualTo("TENANT");
  }

  @Test
  void 공유_중단으로_닫힌_수리_건_요청은_다시_공유해도_되살리지_않는다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    act(caseId, tenant, "start").andExpect(status().isOk());
    act(caseId, tenant, "request-close").andExpect(status().isOk());
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(requests(caseId))
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactlyInAnyOrder(
            tuple("CLOSED", "SHARING_STOPPED"), tuple("CLOSED", "SHARING_STOPPED"));
  }

  @Test
  void 둘_다_그만뒀으면_한쪽만_다시_공유해서는_열지_않고_나머지가_다시_공유할_때_연다() throws Exception {
    // CONS-3f: 남은 제한이 있으면 빠지고 나머지가 다시 공유할 때 나온다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register();
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));
    assertThat(requests(caseId)).isEmpty();

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, seen(tenant));
    assertThat(requests(caseId))
        .extracting(row -> row.get("kind"), row -> row.get("status"))
        .containsExactly(tuple("DEFECT_CONFIRM", "WAITING"));
  }

  @Test
  void 그만둔_동안_고친_내용은_다시_공유하면_고친_내용_확인_요청이_열린다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    correction("WAITING");

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(
            jdbc.queryForList(
                "SELECT status, requested_by_side FROM state.response_request"
                    + " WHERE room_record_id = ? AND kind = 'CORRECTION_CONFIRM'",
                room))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만둔_동안_다시_종료를_요청했으면_닫힌_요청_뒤의_새_판이라_종료_확인을_연다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID caseId = register();
    act(caseId, tenant, "start").andExpect(status().isOk());
    act(caseId, tenant, "request-close").andExpect(status().isOk());
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    // 공유 중단으로 닫힌 뒤 같은 건에 종료를 다시 요청한다(그 판에는 요청이 없음)
    jdbc.update(
        "UPDATE state.response_request SET closed_at = closed_at - interval '1 minute'"
            + " WHERE repair_case_id = ?",
        caseId);

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(requests(caseId))
        .extracting(row -> row.get("kind"), row -> row.get("status"))
        .containsExactlyInAnyOrder(
            tuple("DEFECT_CONFIRM", "CLOSED"),
            tuple("CLOSE_CONFIRM", "CLOSED"),
            tuple("CLOSE_CONFIRM", "WAITING"));
  }

  @Test
  void 다시_공유해_연_요청은_받는_사람에게_서비스_안_알림과_문자_통지를_남긴다() throws Exception {
    // 다시 공유한 사람(집주인)이 받는 쪽: 통지와 기다림이 다시 공유한 때부터다(03 1-4 늦춘 첫 통지)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register();

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    UUID landlordSeat =
        jdbc.queryForObject(
            "SELECT id FROM state.party WHERE room_record_id = ? AND side = 'LANDLORD'",
            UUID.class,
            room);
    assertThat(
            jdbc.queryForList(
                "SELECT n.channel, n.recipient_party_id FROM state.notice n"
                    + " JOIN state.response_request r ON r.id = n.response_request_id"
                    + " WHERE r.repair_case_id = ? AND n.kind = 'REQUEST'",
                caseId))
        .extracting(row -> row.get("channel"), row -> row.get("recipient_party_id"))
        .contains(tuple("IN_APP", landlordSeat))
        .allSatisfy(row -> assertThat(row.toList().get(1)).isEqualTo(landlordSeat));
  }

  @Test
  void 공유_중단으로_닫힌_고친_내용_요청_뒤에_새로_고쳤으면_다시_공유할_때_연다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID closed = correctionRequest();
    jdbc.update(
        "UPDATE state.response_request SET status = 'CLOSED', closed_reason = 'SHARING_STOPPED',"
            + " closed_at = CURRENT_TIMESTAMP - interval '1 hour' WHERE id = ?",
        closed);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    correction("WAITING"); // 닫힌 요청 뒤에 새로 고침

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(
            jdbc.queryForList(
                "SELECT status FROM state.response_request"
                    + " WHERE room_record_id = ? AND kind = 'CORRECTION_CONFIRM'",
                String.class,
                room))
        .containsExactlyInAnyOrder("CLOSED", "WAITING");
  }

  @Test
  void 같은_키로_다시_공유를_다시_보내도_요청은_하나다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register();
    String key = "resume-" + UUID.randomUUID();

    int count = seen(landlord);
    sharing.resume(room, landlord, key, shareConsent, count);
    assertThat(sharing.resume(room, landlord, key, shareConsent, count).replayed()).isTrue();

    assertThat(requests(caseId)).hasSize(1);
  }

  // ---- 다시 공유 때 점검·지불, 받는 측 둘 다(#471 A 7297501920, D 7298952277 5번) ----

  @Test
  void 그만둔_동안_남은_지불은_다시_공유한_사람에게_금액_확인을_열고_공개_시각을_채운다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID payment = pay(register()); // 남은 사람(세입자)이 남겨 요청 없이 기록만 남는다
    assertThat(paymentRequests(payment)).isEmpty();
    assertThat(firstShownAt(payment)).isNull();

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(paymentRequests(payment))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
    assertThat(firstShownAt(payment)).isEqualTo(lastActionAt("RESUME_SHARING"));
  }

  @Test
  void 그만둔_사람이_남긴_새_하자는_남아_있던_사람에게_요청과_서비스_안_알림이_간다() throws Exception {
    // CONS-3l: 받는 사람은 남아 있던 집주인이다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    UUID caseId = register(); // 그만둔 세입자의 새 하자(CONS-3o)

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, seen(tenant));

    assertThat(requests(caseId))
        .extracting(row -> row.get("kind"), row -> row.get("status"))
        .containsExactly(tuple("DEFECT_CONFIRM", "WAITING"));
    assertThat(
            jdbc.queryForList(
                "SELECT n.channel, n.recipient_party_id FROM state.notice n"
                    + " JOIN state.response_request r ON r.id = n.response_request_id"
                    + " WHERE r.repair_case_id = ? AND n.kind = 'REQUEST'",
                caseId))
        .extracting(row -> row.get("channel"), row -> row.get("recipient_party_id"))
        .contains(tuple("IN_APP", seatId(PartySide.LANDLORD)))
        .allSatisfy(row -> assertThat(row.toList().get(1)).isEqualTo(seatId(PartySide.LANDLORD)));
  }

  @Test
  void 차례로_그만둔_뒤_남은_지불은_나머지가_다시_공유할_때_열고_공개_시각도_그때_채운다() throws Exception {
    // t1 집주인 그만둠 → t2 세입자가 지불(요청 없음) → t3 세입자도 그만둠 → t4 집주인 다시 공유 → t5 세입자 다시 공유
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID payment = pay(register());
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));
    // t4: 세입자의 제한이 남아 묻지 않고 공개 시각도 비워 둔다
    assertThat(paymentRequests(payment)).isEmpty();
    assertThat(firstShownAt(payment)).isNull();

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, seen(tenant));
    // t5: 받는 측은 다시 공유하지 않은 집주인이지만 두 측 모두로 부르므로 연다
    assertThat(paymentRequests(payment))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
    assertThat(firstShownAt(payment)).isEqualTo(lastActionAt("RESUME_SHARING"));
  }

  @Test
  void 차례로_그만둔_뒤_남은_고친_내용은_나머지가_다시_공유할_때_요청을_연다() {
    // #698 리뷰 6124485747 1번이 고쳐져 요청 없는 고친 내용이 두 번째 그만두기에도 남는다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    correction("WAITING");
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));
    assertThat(correctionRequests()).isEmpty();

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, seen(tenant));
    assertThat(correctionRequests())
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만둔_동안_보낸_점검_확인은_다시_공유하면_점검_확인_요청이_열린다() throws Exception {
    // 남은 세입자가 [확인 요청]을 보냈지만 상대가 그만둔 동안이라 점검만 확인 요청 상태다(InspectionStateStore 첫 요청)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID inspection = requestedInspection(0);
    assertThat(inspectionRequests(inspection)).isEmpty();

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(inspectionRequests(inspection))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만두기_전에_물었던_지불과_점검은_다시_공유해도_다시_묻지_않는다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID payment = pay(register()); // 연결된 상대라 바로 금액 확인이 열린다
    UUID inspection = requestedInspection(1); // 연결된 상대라 바로 점검 확인이 열린다
    assertThat(paymentRequests(payment)).hasSize(1);
    assertThat(inspectionRequests(inspection)).hasSize(1);

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(paymentRequests(payment))
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"));
    // 공유 중단으로 닫힌 요청이 덮던 항목만 남았으니 되살리지 않는다(03 6-6 8번, 요청한 쪽의 [확인 요청] 다시)
    assertThat(inspectionRequests(inspection))
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"));
  }

  // ---- 그만둔 동안 더하거나 보충한 점검 항목(#737) ----

  @Test
  void 그만둔_동안_상대_측이_잠긴_뒤_더한_항목은_다시_공유하면_그_방향_요청이_열린다() throws Exception {
    // 세입자가 쓴 점검이 집주인의 답으로 잠긴 뒤, 세입자가 그만둔 동안 집주인이 "잠긴 뒤 추가"를 더한다(INSP-1e)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID inspection = requestedInspection(1);
    respondItem(landlord, itemsOf(inspection, "TENANT").getFirst(), "ACK", null);
    assertThat(inspectionStatus(inspection)).isEqualTo("LOCKED");
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    addItem(landlord, inspection);
    assertThat(inspectionRequests(inspection, "LANDLORD")).isEmpty();

    sharing.resume(room, tenant, "resume-" + UUID.randomUUID(), shareConsent, seen(tenant));

    assertThat(inspectionRequests(inspection, "LANDLORD"))
        .extracting(row -> row.get("status"))
        .containsExactly("WAITING");
    // 답해서 닫힌 세입자 방향은 다시 묻지 않는다
    assertThat(inspectionRequests(inspection, "TENANT"))
        .extracting(row -> row.get("status"))
        .containsExactly("ANSWERED");
  }

  @Test
  void 공유_중단으로_닫힌_방향에_그만둔_동안_항목을_더하면_새_요청을_열고_옛_요청의_근거는_쓰지_않는다() throws Exception {
    // decisions 2026-12-01 #737 (가): 같은 방향의 옛 항목도 새 요청의 기한을 따르고, 닫힌 옛 요청은 그대로다(D 7303738024)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID inspection = requestedInspection(1);
    UUID old = (UUID) inspectionRequests(inspection).getFirst().get("id");
    // 옛 요청은 전달·열람까지 되어 기다림이 시작됐다(시간 경과 흉내)
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = now() - interval '1 day',"
            + " renotify_due_at = now() + interval '1 day',"
            + " unconfirmed_due_at = now() + interval '2 days' WHERE id = ?",
        old);
    jdbc.update(
        "UPDATE state.notice SET status = 'VIEWED', delivered_at = now() - interval '1 day',"
            + " viewed_at = now() - interval '1 day' WHERE response_request_id = ?",
        old);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    Map<String, Object> oldBefore = requestRow(old);
    List<Map<String, Object>> oldNotices = noticesOf(old);
    addItem(tenant, inspection); // 상대가 그만둔 동안이라 요청은 열리지 않는다
    assertThat(inspectionRequests(inspection)).hasSize(1);

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));
    Instant resumedAt = lastActionAt("RESUME_SHARING");

    List<Map<String, Object>> rows = inspectionRequests(inspection, "TENANT");
    assertThat(rows)
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"), tuple("WAITING", null));
    UUID fresh = (UUID) rows.get(1).get("id");
    // 옛 요청 행과 그 통지는 그대로다(되살리지 않음)
    assertThat(requestRow(old)).isEqualTo(oldBefore);
    assertThat(noticesOf(old)).isEqualTo(oldNotices);
    // 새 기한은 새 요청 행·새 첫 통지로만 시작한다: 옛 요청의 전달·열람 시각을 이어받지 않는다
    Map<String, Object> created = requestRow(fresh);
    assertThat(toInstant(created.get("created_at"))).isEqualTo(resumedAt);
    for (String column : List.of("first_notified_at", "renotify_due_at", "unconfirmed_due_at")) {
      Instant at = toInstant(created.get(column));
      assertThat(at == null || !at.isBefore(resumedAt)).as(column).isTrue();
    }
    assertThat(noticesOf(fresh))
        .isNotEmpty()
        .allSatisfy(n -> assertThat(toInstant(n.get("created_at"))).isAfterOrEqualTo(resumedAt))
        .allSatisfy(n -> assertThat(n.get("delivered_at")).isNull())
        .allSatisfy(n -> assertThat(n.get("viewed_at")).isNull());
    // 같은 방향의 옛 항목도 확인 기다림 그대로 새 요청 아래에 있다
    assertThat(itemStatuses(inspection, "TENANT")).hasSize(2).containsOnly("PENDING");
  }

  @Test
  void 그만둔_동안_보충한_항목은_다시_공유하면_그_방향_요청이_열린다() throws Exception {
    // 03 H "잠기는 조건": 상대가 그만뒀으면 보충은 남되 요청은 다시 열지 않는다. 다시 공유할 때 보충 시각이 새 사실이다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID inspection = requestedInspection(2);
    UUID item = itemsOf(inspection, "TENANT").getFirst();
    respondItem(landlord, item, "NEED_MORE", "사진이 흐려요");
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    supplementItem(tenant, item);
    assertThat(itemStatuses(inspection, "TENANT")).containsOnly("PENDING");
    assertThat(inspectionRequests(inspection))
        .extracting(row -> row.get("status"))
        .containsExactly("CLOSED");

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(inspectionRequests(inspection, "TENANT"))
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"), tuple("WAITING", null));
  }

  @Test
  void 미확인으로_열린_방향은_다시_공유해도_새_요청이_없고_옛_미확인_항목의_상태와_시각은_그대로다() throws Exception {
    // D 7303738024: 상대 미확인 항목은 그대로여야 한다. 미확인 요청은 공유 중단으로 닫히지 않아(CloseAllScope, #370 Q4) 그 방향에
    // 상대 미확인 항목이 있으면 요청은 늘 열려 있다. 그래서 그만둔 동안 더한 항목은 그 요청에 묶이고(03 H "미확인 뒤 더한 항목") 새 요청은 없다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    UUID inspection = requestedInspection(1);
    UUID old = (UUID) inspectionRequests(inspection).getFirst().get("id");
    jdbc.update(
        "UPDATE state.response_request SET first_notified_at = now() - interval '4 days',"
            + " renotify_due_at = now() - interval '2 days',"
            + " unconfirmed_due_at = now() - interval '1 minute' WHERE id = ?",
        old);
    unconfirmedWorker.runOnce(50);
    UUID unconfirmed = itemsOf(inspection, "TENANT").getFirst();
    Map<String, Object> itemBefore = itemRow(unconfirmed);
    assertThat(itemBefore).containsEntry("status", "UNCONFIRMED");
    Instant markedAt = lastActionAt("MARK_UNCONFIRMED");

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    Map<String, Object> requestBefore = requestRow(old);
    assertThat(requestBefore).containsEntry("status", "UNCONFIRMED");
    addItem(tenant, inspection); // 모두 미확인으로 자동 잠긴 뒤 추가

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(inspectionRequests(inspection, "TENANT"))
        .extracting(row -> row.get("id"))
        .containsExactly(old);
    assertThat(requestRow(old)).isEqualTo(requestBefore);
    assertThat(itemRow(unconfirmed)).isEqualTo(itemBefore);
    assertThat(lastActionAt("MARK_UNCONFIRMED")).isEqualTo(markedAt);
  }

  @Test
  void 정산_완료_뒤_다시_공유하면_요청을_열지_않는다() throws Exception {
    // CONS-3i
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    pay(register());
    correction("WAITING");
    requestedInspection(1);
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.response_request WHERE room_record_id = ?",
                Integer.class,
                room))
        .isZero();
  }

  @Test
  void 거주_종료_뒤_다시_공유하면_정산을_마무리하는_요청만_연다() throws Exception {
    // 03 1-4 "다시 공유한 뒤 새 확인 요청": 지불 금액 확인·점검은 열고 새 하자 확인은 열지 않는다(CONS-3o)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register();
    UUID payment = pay(caseId);
    UUID inspection = requestedInspection(1);
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    sharing.resume(room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord));

    assertThat(requests(caseId)).isEmpty();
    assertThat(paymentRequests(payment))
        .extracting(row -> row.get("status"))
        .containsExactly("WAITING");
    assertThat(inspectionRequests(inspection))
        .extracting(row -> row.get("status"))
        .containsExactly("WAITING");
  }

  @Test
  void 요청을_열다_실패하면_다시_공유와_먼저_연_요청이_함께_되돌아간다() throws Exception {
    // CONS-3m: 같은 트랜잭션. 점검 포트가 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음)
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register(); // 점검보다 먼저 여는 하자 확인
    doThrow(new IllegalStateException("점검을 읽지 못함"))
        .when(AopTestUtils.<InspectionsAwaitingReshare>getUltimateTargetObject(inspectionsAwaiting))
        .ofResharing(room);

    assertThatThrownBy(() ->
            sharing.resume(
                room, landlord, "resume-" + UUID.randomUUID(), shareConsent, seen(landlord)))
        .isInstanceOf(IllegalStateException.class);

    assertThat(seat(PartySide.LANDLORD)).containsEntry("status", "SHARING_STOPPED");
    assertThat(requests(caseId)).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'RESUME_SHARING'",
                Integer.class,
                room))
        .isZero();
  }

  // ---- 도우미 ----

  /** 세입자가 그 수리 건에 남긴 실제 지불 기록(MONEY-1). */
  private UUID pay(UUID caseId) {
    return payments
        .record(
            access.require(room, tenant),
            "pay-" + Uuids.v7(),
            caseId,
            new PaymentCreateRequest(
                new PayerRequest(PayerKind.TENANT, null),
                new PayeeRequest(PayeeKind.VENDOR, null),
                30_000L,
                LocalDate.of(2026, 11, 27),
                null,
                List.of(),
                true))
        .id();
  }

  private List<Map<String, Object>> paymentRequests(UUID payment) {
    return jdbc.queryForList(
        "SELECT status, closed_reason, requested_by_side FROM state.response_request"
            + " WHERE payment_id = ? AND kind = 'AMOUNT_CONFIRM'",
        payment);
  }

  private List<Map<String, Object>> correctionRequests() {
    return jdbc.queryForList(
        "SELECT status, requested_by_side FROM state.response_request"
            + " WHERE room_record_id = ? AND kind = 'CORRECTION_CONFIRM'",
        room);
  }

  private List<Map<String, Object>> inspectionRequests(UUID inspection) {
    return jdbc.queryForList(
        "SELECT id, status, closed_reason, requested_by_side FROM state.response_request"
            + " WHERE inspection_id = ? AND kind = 'INSPECTION_CONFIRM' ORDER BY created_at, id",
        inspection);
  }

  private List<Map<String, Object>> inspectionRequests(UUID inspection, String requestedBy) {
    return jdbc.queryForList(
        "SELECT id, status, closed_reason FROM state.response_request"
            + " WHERE inspection_id = ? AND kind = 'INSPECTION_CONFIRM' AND requested_by_side = ?"
            + " ORDER BY created_at, id",
        inspection,
        requestedBy);
  }

  private Map<String, Object> requestRow(UUID request) {
    return jdbc.queryForMap(
        "SELECT status, closed_reason, closed_at, first_notified_at, renotify_due_at,"
            + " unconfirmed_due_at, created_at FROM state.response_request WHERE id = ?",
        request);
  }

  private List<Map<String, Object>> noticesOf(UUID request) {
    return jdbc.queryForList(
        "SELECT id, channel, status, created_at, delivered_at, viewed_at FROM state.notice"
            + " WHERE response_request_id = ? ORDER BY created_at, id",
        request);
  }

  private Map<String, Object> itemRow(UUID item) {
    return jdbc.queryForMap(
        "SELECT status, confirmed_version_id, version FROM state.inspection_item WHERE id = ?",
        item);
  }

  private List<UUID> itemsOf(UUID inspection, String addedBy) {
    return jdbc.queryForList(
        "SELECT id FROM state.inspection_item WHERE inspection_id = ? AND added_by_side = ?"
            + " ORDER BY id",
        UUID.class,
        inspection,
        addedBy);
  }

  private List<String> itemStatuses(UUID inspection, String addedBy) {
    return jdbc.queryForList(
        "SELECT status FROM state.inspection_item WHERE inspection_id = ? AND added_by_side = ?",
        String.class,
        inspection,
        addedBy);
  }

  private String inspectionStatus(UUID inspection) {
    return jdbc.queryForObject(
        "SELECT status FROM state.inspection WHERE id = ?", String.class, inspection);
  }

  private static Instant toInstant(Object value) {
    return value == null ? null : ((Timestamp) value).toInstant();
  }

  /** 세입자가 쓰고 항목 {@code count}개로 [확인 요청]을 보낸 입주 점검(INSP-1, 0개면 "하자 기록 없음" 확인 INSP-1c). */
  private UUID requestedInspection(int count) throws Exception {
    // 입주 점검은 입주일이 있어야 시작한다
    jdbc.update("UPDATE state.room_record SET move_in_date = DATE '2026-03-01' WHERE id = ?", room);
    String body =
        mvc.perform(
                post("/api/rooms/{id}/inspections", room)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "start-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"kind\":\"MOVE_IN\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID inspection = UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    for (int i = 0; i < count; i++) {
      addItem(tenant, inspection);
    }
    mvc.perform(
            post("/api/inspections/{id}/request-confirm", inspection)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "request-" + UUID.randomUUID()))
        .andExpect(status().isOk());
    return inspection;
  }

  private void addItem(UUID member, UUID inspection) throws Exception {
    mvc.perform(
            post("/api/inspections/{id}/items", inspection)
                .with(loginAs(member))
                .header("Idempotency-Key", "item-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"description\":\"벽지 찢어짐\",\"uploadTickets\":[]}"))
        .andExpect(status().isCreated());
  }

  private void respondItem(UUID member, UUID item, String answer, String reason) throws Exception {
    mvc.perform(
            post("/api/inspection-items/{id}/respond", item)
                .with(loginAs(member))
                .header("Idempotency-Key", "respond-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"answer\":\""
                        + answer
                        + "\""
                        + (reason == null ? "" : ",\"reason\":\"" + reason + "\"")
                        + ",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());
  }

  private void supplementItem(UUID member, UUID item) throws Exception {
    mvc.perform(
            post("/api/inspection-items/{id}/supplement", item)
                .with(loginAs(member))
                .header("Idempotency-Key", "supplement-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\":\"밝게 다시 찍었어요\"}"))
        .andExpect(status().isOk());
  }

  private Instant firstShownAt(UUID payment) {
    Timestamp at =
        jdbc.queryForObject(
            "SELECT first_shown_at FROM state.payment WHERE id = ?", Timestamp.class, payment);
    return at == null ? null : at.toInstant();
  }

  private Instant lastActionAt(String type) {
    return jdbc.queryForObject(
            "SELECT max(created_at) FROM record.action WHERE room_record_id = ? AND type = ?",
            Timestamp.class,
            room,
            type)
        .toInstant();
  }

  private UUID seatId(PartySide side) {
    return jdbc.queryForObject(
        "SELECT id FROM state.party WHERE room_record_id = ? AND side = ?",
        UUID.class,
        room,
        side.name());
  }

  /** 다시 공유 전에 미리보기로 본 기록 수(CONS-3h). */
  private int seen(UUID memberId) {
    return sharing.preview(room, memberId).recordCount();
  }

  private void noteProgress(UUID caseId, String text) throws Exception {
    mvc.perform(
            post("/api/repair-cases/{id}/progress-notes", caseId)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "note-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"" + text + "\"}"))
        .andExpect(status().isCreated());
  }

  private UUID correction(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.correction_request
          (id, room_record_id, field, new_value, target_key, requested_by_side, status,
           created_at, version)
        VALUES (?, ?, 'MOVE_IN_DATE', '"2026-11-01"'::jsonb, ?, 'TENANT', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        "MOVE_IN_DATE:" + room,
        status);
    return id;
  }

  // ---- 공유를 그만둔 적 있는 호실의 탈퇴(#314 (라), #432 임시 막음을 지움) ----

  @Test
  void 그만둔_사람이_그만둔_뒤_남긴_새_하자는_탈퇴해도_남은_사람에게_계속_보이지_않는다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    UUID mine = register(); // 그만둔 사람의 나만 보는 새 하자(CONS-3o)

    withdraw(tenant);

    assertThat(seat(PartySide.TENANT))
        .containsEntry("status", "WITHDRAWN")
        .containsEntry("sharing_stopped_at", actionAt("STOP_SHARING"));
    detail(mine, landlord).andExpect(status().isNotFound());
    assertThat(caseFirstShownAt(mine)).isNull(); // 초안으로 남아 탈퇴 삭제 ①의 대상
    // 남은 사람은 공유 중이라 "이제 보여요"가 없다
    assertThat(topics(landlord))
        .contains("COUNTERPART_WITHDRAWN")
        .doesNotContain("COUNTERPART_WITHDRAWN_REVEALED");
  }

  @Test
  void 상대가_그만둔_동안_남긴_하자는_탈퇴하면_공동_기록으로_남고_그_시각에_보인다() throws Exception {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID kept = register(); // 남은 사람(세입자)이 상대 중단 동안 남긴 기록
    detail(kept, landlord).andExpect(status().isNotFound()); // 그만둔 사람에게는 아직 안 보임
    assertThat(caseFirstShownAt(kept)).isNull();

    Instant at = withdraw(tenant);

    // 상대 탈퇴로 그만둔 사람의 보기 고정이 풀리고(CONS-3p), 그 기록은 탈퇴 시각에 공개된다(#580)
    detail(kept, landlord).andExpect(status().isOk());
    assertThat(caseFirstShownAt(kept)).isEqualTo(Timestamp.from(at));
    assertThat(seat(PartySide.LANDLORD)).containsEntry("status", "SHARING_STOPPED");
    // 그 기록이 이제 보이므로 상대 탈퇴 알림이 "이제 보여요" 주제다(03 6-4, #370 Q11)
    assertThat(topics(landlord))
        .contains("COUNTERPART_WITHDRAWN_REVEALED")
        .doesNotContain("COUNTERPART_WITHDRAWN");
  }

  @Test
  void 상대가_그만둔_동안_남긴_기록이_없으면_탈퇴_알림에_이제_보여요가_없다() {
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());

    withdraw(tenant);

    assertThat(topics(landlord))
        .contains("COUNTERPART_WITHDRAWN")
        .doesNotContain("COUNTERPART_WITHDRAWN_REVEALED");
  }

  @Test
  void 탈퇴_전_안내는_지워질_기록과_상대에게_보일_기록을_센다() throws Exception {
    // KEEP-4e(#314 7311473259·7313832422): 그만둔 사람(집주인)의 새 하자는 지워지고, 세입자가 그동안 남긴 하자는 남아 보인다
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    // 상대가 연결된 적 있는 호실이라야 공동 기록(sharedRooms)이다
    jdbc.update(
        "UPDATE state.room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    register(); // 세입자: 상대가 그만둔 동안
    registerAs(landlord); // 집주인: 그만둔 뒤 나만 보는 새 하자

    assertThat(roomQueries.withdrawalImpact(landlord))
        .satisfies(impact -> {
          assertThat(impact.unseenRecords()).isEqualTo(1);
          assertThat(impact.revealedRecords()).isZero();
        });
    assertThat(roomQueries.withdrawalImpact(tenant))
        .satisfies(impact -> {
          assertThat(impact.unseenRecords()).isZero();
          assertThat(impact.revealedRecords()).isEqualTo(1);
        });
  }

  @Test
  void 상대가_그만둔_동안_만든_건은_탈퇴하면_보이므로_그_뒤_내가_남긴_진행_상황은_삭제2로_센다() throws Exception {
    // 그 건은 탈퇴 저장의 공개 시각 채우기(#580)로 ① 대상이 아니게 된다. 미리보기도 같은 기준으로 뺀다(#314 7315331443)
    jdbc.update(
        "UPDATE state.room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    UUID caseId = register(); // 세입자: 상대가 그만둔 동안이라 아직 보인 적 없음
    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    noteProgress(caseId, "그만둔 뒤 남긴 진행 상황");

    assertThat(roomQueries.withdrawalImpact(tenant))
        .satisfies(impact -> {
          assertThat(impact.unseenRecords()).isEqualTo(1);
          assertThat(impact.revealedRecords()).isEqualTo(1);
        });
  }

  /** 세입자가 요청한, 이 호실 입주일 기록의 기다리는 고친 내용 확인 요청(이미 전달됨). */
  private UUID correctionRequest() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.response_request
          (id, room_record_id, kind, requested_by_side, first_notified_at, status, created_at,
           version)
        VALUES (?, ?, 'CORRECTION_CONFIRM', 'TENANT', CURRENT_TIMESTAMP, 'WAITING',
                CURRENT_TIMESTAMP, 0)
        """,
        id,
        room);
    return id;
  }

  /**
   * 탈퇴의 호실 쪽 일({@link RoomWithdrawalService})을 auth 탈퇴와 같은 순서로 한 트랜잭션에서 부른다: 호실 잠금 → 회원 가림 → 자리
   * 바꾸기. 회원 행 가림은 이 테스트의 관심이 아니라 상태만 바꾼다.
   *
   * @return 탈퇴 시각(마이크로초)
   */
  private Instant withdraw(UUID memberId) {
    Instant at = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          List<UUID> locked = withdrawals.lockRoomsOf(memberId);
          jdbc.update(
              "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?",
              Timestamp.from(at),
              memberId);
          assertThat(withdrawals.leave(memberId, locked, at)).isTrue();
        });
    return at;
  }

  private List<String> topics(UUID memberId) {
    return jdbc.queryForList(
        "SELECT topic FROM state.in_app_notification"
            + " WHERE member_id = ? AND room_record_id = ? AND topic IS NOT NULL",
        String.class,
        memberId,
        room);
  }

  private Timestamp caseFirstShownAt(UUID caseId) {
    return jdbc.queryForObject(
        "SELECT first_shown_at FROM state.repair_case WHERE id = ?", Timestamp.class, caseId);
  }

  private Timestamp actionAt(String type) {
    return jdbc.queryForObject(
        "SELECT created_at FROM record.action WHERE room_record_id = ? AND type = ?",
        Timestamp.class,
        room,
        type);
  }

  private Map<String, Object> seat(PartySide side) {
    return jdbc.queryForMap(
        "SELECT status, sharing_stopped_at FROM state.party WHERE room_record_id = ? AND side = ?",
        room,
        side.name());
  }

  private List<Map<String, Object>> requests(UUID caseId) {
    return jdbc.queryForList(
        "SELECT kind, status, closed_reason, closed_at FROM state.response_request"
            + " WHERE repair_case_id = ?",
        caseId);
  }

  private ResultActions detail(UUID caseId, UUID memberId) throws Exception {
    return mvc.perform(get("/api/repair-cases/{id}", caseId).with(loginAs(memberId)));
  }

  private UUID register() throws Exception {
    return registerAs(tenant);
  }

  private UUID registerAs(UUID member) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(member))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
                            + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                            + "\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private ResultActions act(UUID caseId, UUID memberId, String action) throws Exception {
    return mvc.perform(
        post("/api/repair-cases/{id}/" + action, caseId)
            .with(loginAs(memberId))
            .header("Idempotency-Key", action + "-" + UUID.randomUUID()));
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

  private void connected(PartySide side, UUID memberId) {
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

  private UUID invited(PartySide side) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, status, invite_phone, invite_id, created_at, version)
        VALUES (?, ?, ?, 'INVITED', '01012345678', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side.name(),
        UUID.randomUUID());
    return id;
  }

  private UUID inviteLink(UUID partyId, UUID issuedBy) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.link
          (id, room_record_id, kind, party_id, token_hash, issued_by_member_id, created_at, version)
        VALUES (?, ?, 'INVITE', ?, ?, ?, ?, 0)
        """,
        id,
        room,
        partyId,
        "hash-" + id,
        issuedBy,
        Timestamp.from(Instant.now()));
    return id;
  }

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
