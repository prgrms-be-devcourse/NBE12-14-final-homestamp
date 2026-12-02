package com.chilsuitjo.back.settlement.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 정산 자동 마감 작업자(06 KEEP-2a·2b, #537)를 pipeline·진짜 DB(PostgreSQL)까지 띄워 본다. 기한은 지금 시각 기준으로 DB에 직접
 * 둔다(작업자는 진짜 시계로 돈다). 다른 시험의 호실이 같은 DB에 있어도 이 시험이 만든 호실만 센다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AutocloseWorkerTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AutocloseWorker worker;
  @Autowired private RoomQueryService rooms;
  @Autowired private SettlementService settlements;
  @Autowired private ActionPipeline pipeline;
  @Autowired private RoomGateReader roomGates;
  @Autowired private CounterpartReader counterparts;
  @Autowired private InAppNotifier notifier;
  @Autowired private PlatformTransactionManager transactionManager;

  @BeforeEach
  void region() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
  }

  @Test
  void KEEP_2a_기한이_지난_호실을_여럿_마감하고_정산을_연_적_없는_호실도_마감한다() throws Exception {
    Seats opened = endedRoom(Duration.ofMinutes(-10));
    openSettlement(opened);
    Seats neverOpened = endedRoom(Duration.ofMinutes(-5));

    worker.runOnce(1); // 쪽 크기 1로도 다음 쪽을 이어 읽는다

    for (Seats room : List.of(opened, neverOpened)) {
      assertThat(roomStatus(room)).isEqualTo("SETTLED");
      assertThat(actions(room, "AUTOCLOSE")).isOne();
      assertThat(actions(room, "OPEN_SETTLEMENT")).isEqualTo(room == opened ? 1 : 0);
      assertThat(notices(room)).isZero(); // 기한이 지난 호실에는 예고를 보내지 않는다
    }
  }

  @Test
  void 기한_전이거나_이미_정산_완료인_호실은_마감하지_않는다() {
    Seats notYet = endedRoom(Duration.ofDays(40));
    Seats settled = endedRoom(Duration.ofMinutes(-10));
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', settled_at = CURRENT_TIMESTAMP,"
            + " delete_due_at = CURRENT_TIMESTAMP + interval '365 days' WHERE id = ?",
        settled.room());

    worker.runOnce(100);

    assertThat(roomStatus(notYet)).isEqualTo("ENDED");
    assertThat(actions(notYet, "AUTOCLOSE")).isZero();
    assertThat(notices(notYet)).isZero(); // 30일보다 멀다
    assertThat(actions(settled, "AUTOCLOSE")).isZero();
    assertThat(notices(settled)).isZero();
  }

  @Test
  void 사람이_먼저_정산을_끝냈으면_작업자는_행동도_알림도_남기지_않는다() throws Exception {
    Seats room = endedRoom(Duration.ofMinutes(-10));
    UUID settlement = openSettlement(room);
    mvc.perform(
            post("/api/settlements/{id}/finish", settlement)
                .with(loginAs(room.tenant()))
                .header("Idempotency-Key", "finish"))
        .andExpect(status().isOk());
    int seen =
        jdbc.queryForObject(
            "SELECT snapshot_no FROM state.settlement WHERE id = ?", Integer.class, settlement);
    mvc.perform(
            post("/api/settlements/{id}/finish/confirm", settlement)
                .with(loginAs(room.landlord()))
                .header("Idempotency-Key", "confirm")
                .contentType("application/json")
                .content("{\"seenVersionNo\":" + seen + "}"))
        .andExpect(jsonPath("$.settled").value(true));

    worker.runOnce(100);

    assertThat(actions(room, "AUTOCLOSE")).isZero();
    assertThat(actions(room, "CONFIRM_FINISH")).isOne();
  }

  @Test
  void 다시_돌아도_마감_행동과_예고는_한_번씩이다() {
    Seats due = endedRoom(Duration.ofMinutes(-10));
    Seats soon = endedRoom(Duration.ofDays(20));

    worker.runOnce(100);
    worker.runOnce(100);

    assertThat(actions(due, "AUTOCLOSE")).isOne();
    assertThat(notices(soon)).isEqualTo(2);
    assertThat(noticeKeys(soon)).containsOnly("AUTOCLOSE_SOON:" + soon.room() + ":30").hasSize(2);
  }

  @Test
  void 작업자_둘이_함께_돌아도_마감_행동과_예고는_한_번씩이다() throws Exception {
    Seats due = endedRoom(Duration.ofMinutes(-10));
    Seats soon = endedRoom(Duration.ofDays(3));

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Callable<AutocloseWorker.RunResult> run = () -> worker.runOnce(100);
      List<Future<AutocloseWorker.RunResult>> runs = pool.invokeAll(List.of(run, run));
      for (Future<AutocloseWorker.RunResult> f : runs) {
        f.get();
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(actions(due, "AUTOCLOSE")).isOne();
    assertThat(roomStatus(due)).isEqualTo("SETTLED");
    assertThat(noticeKeys(soon)).containsOnly("AUTOCLOSE_SOON:" + soon.room() + ":7").hasSize(2);
  }

  @Test
  void KEEP_2b_30일_차례_뒤_7일_차례가_따로_한_번씩_가고_배포_때_지난_차례는_건너뛴다() {
    Seats room = endedRoom(Duration.ofDays(20));
    worker.runOnce(100);
    assertThat(noticeKeys(room)).containsOnly("AUTOCLOSE_SOON:" + room.room() + ":30");

    // 시간이 흘러 7일 안으로 들어왔다(기한을 당겨 흉내 냄)
    setDue(room, Duration.ofDays(6));
    worker.runOnce(100);
    assertThat(noticeKeys(room))
        .containsExactlyInAnyOrder(
            "AUTOCLOSE_SOON:" + room.room() + ":30",
            "AUTOCLOSE_SOON:" + room.room() + ":30",
            "AUTOCLOSE_SOON:" + room.room() + ":7",
            "AUTOCLOSE_SOON:" + room.room() + ":7");

    // 작업자가 처음 돌 때 이미 7일 안이면 30일 차례는 보내지 않는다
    Seats late = endedRoom(Duration.ofDays(2));
    worker.runOnce(100);
    assertThat(noticeKeys(late)).containsOnly("AUTOCLOSE_SOON:" + late.room() + ":7");
  }

  @Test
  void KEEP_2b_공유를_그만둔_사람도_예고를_받고_탈퇴한_자리와_연결_전_자리는_받지_않는다() {
    Seats stopped = endedRoom(Duration.ofDays(20));
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        Timestamp.from(Instant.now()),
        stopped.room());
    Seats withdrawn = endedRoom(Duration.ofDays(20));
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        withdrawn.room());

    worker.runOnce(100);

    assertThat(recipients(stopped)).containsExactlyInAnyOrder(stopped.tenant(), stopped.landlord());
    assertThat(recipients(withdrawn)).containsExactly(withdrawn.tenant());
    assertThat(
            jdbc.queryForObject(
                "SELECT kind FROM state.in_app_notification WHERE room_record_id = ? LIMIT 1",
                String.class,
                stopped.room()))
        .isEqualTo("SERVICE");
  }

  @Test
  void KEEP_2a_공유를_그만둔_호실도_기한이_지나면_마감한다() {
    Seats room = endedRoom(Duration.ofMinutes(-10));
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(Instant.now()),
        room.room());

    worker.runOnce(100);

    assertThat(roomStatus(room)).isEqualTo("SETTLED");
    assertThat(actions(room, "AUTOCLOSE")).isOne();
  }

  @Test
  void 한_호실이_실패해도_다음_호실은_이어_가고_실패한_호실은_다음_차례에_마감한다() {
    Seats first = endedRoom(Duration.ofDays(-2));
    Seats second = endedRoom(Duration.ofDays(-1));
    SettlementService flaky = mock(SettlementService.class);
    when(flaky.autocloseStep())
        .thenThrow(new IllegalStateException("잠깐 실패"))
        .thenAnswer(inv -> settlements.autocloseStep());
    AutocloseWorker once =
        new AutocloseWorker(
            rooms,
            flaky,
            pipeline,
            roomGates,
            counterparts,
            notifier,
            transactionManager,
            Clock.systemUTC(),
            Duration.ofDays(30));

    // 쪽 크기 1: 실패한 호실 뒤로 커서가 넘어가 같은 실행에서 다시 잡지 않고, 다음 쪽(뒤 호실)은 그대로 처리한다
    once.runOnce(1);
    // 기한이 이른 호실이 먼저라 그 호실이 실패한다. 다른 시험의 기한 지난 호실이 앞에 있으면 그 호실이 실패를 받을 수 있어, 첫 실행 뒤에는 뒤 호실만 본다
    assertThat(roomStatus(second)).isEqualTo("SETTLED");

    once.runOnce(100);
    assertThat(roomStatus(first)).isEqualTo("SETTLED");
    assertThat(actions(first, "AUTOCLOSE")).isOne();
    assertThat(actions(second, "AUTOCLOSE")).isOne();
  }

  @Test
  void 알림_만료가_예고_차례_창보다_짧으면_뜨지_않는다() {
    assertThatThrownBy(() ->
            new AutocloseWorker(
                rooms,
                settlements,
                pipeline,
                roomGates,
                counterparts,
                notifier,
                transactionManager,
                Clock.systemUTC(),
                Duration.ofDays(22)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("23일");
  }

  @Test
  void 한_번만_알림은_같은_키면_두_번째에_false이고_잘못된_입력은_막는다() {
    Seats room = endedRoom(Duration.ofDays(40));
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    InfoCommand command = InfoCommand.room(room.tenant(), room.room(), InAppTopic.AUTOCLOSE_SOON);

    assertThat((boolean) tx.execute(s -> notifier.notifyOnce(command, "once-test:" + room.room())))
        .isTrue();
    assertThat((boolean) tx.execute(s -> notifier.notifyOnce(command, "once-test:" + room.room())))
        .isFalse();
    assertThat(notices(room)).isOne();

    assertThatThrownBy(() -> tx.execute(s -> notifier.notifyOnce(command, "x".repeat(121))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            tx.execute(s ->
                notifier.notifyOnce(
                    InfoCommand.room(room.tenant(), room.room(), InAppTopic.PHOTO_ERASED),
                    "digest")))
        .isInstanceOf(IllegalArgumentException.class);
    // 트랜잭션 밖에서는 부를 수 없다(MANDATORY)
    assertThatThrownBy(() -> notifier.notifyOnce(command, "outside"))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  // ---- 도우미 ----

  private record Seats(UUID room, UUID tenant, UUID landlord) {}

  /** 두 측이 연결된 거주 종료 호실. 자동 마감 기한은 지금 + {@code untilDue}. */
  private Seats endedRoom(Duration untilDue) {
    UUID room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, move_in_date, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', ?, 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room,
        Date.valueOf(LocalDate.parse("2026-03-01")));
    UUID tenant = member();
    UUID landlord = member();
    seat(room, PartySide.TENANT, tenant);
    seat(room, PartySide.LANDLORD, landlord);
    Seats seats = new Seats(room, tenant, landlord);
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    setDue(seats, untilDue);
    return seats;
  }

  private void setDue(Seats room, Duration untilDue) {
    jdbc.update(
        "UPDATE state.room_record SET autoclose_due_at = ? WHERE id = ?",
        Timestamp.from(Instant.now().plus(untilDue)),
        room.room());
  }

  private UUID openSettlement(Seats room) throws Exception {
    String body =
        mvc.perform(
                post("/api/rooms/{id}/settlement", room.room())
                    .with(loginAs(room.landlord()))
                    .header("Idempotency-Key", "open-" + room.room()))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private String roomStatus(Seats room) {
    return jdbc.queryForObject(
        "SELECT status FROM state.room_record WHERE id = ?", String.class, room.room());
  }

  private long actions(Seats room, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = ?",
        Long.class,
        room.room(),
        type);
  }

  private long notices(Seats room) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.in_app_notification WHERE room_record_id = ?"
            + " AND topic = 'AUTOCLOSE_SOON'",
        Long.class,
        room.room());
  }

  private List<String> noticeKeys(Seats room) {
    return jdbc.queryForList(
        "SELECT group_key FROM state.in_app_notification WHERE room_record_id = ?"
            + " AND topic = 'AUTOCLOSE_SOON'",
        String.class,
        room.room());
  }

  private List<UUID> recipients(Seats room) {
    return jdbc.queryForList(
        "SELECT member_id FROM state.in_app_notification WHERE room_record_id = ?"
            + " AND topic = 'AUTOCLOSE_SOON'",
        UUID.class,
        room.room());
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
}
