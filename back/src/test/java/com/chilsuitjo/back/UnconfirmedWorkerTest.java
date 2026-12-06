package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestUnconfirmed;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.notification.rule.UnconfirmedKey;
import com.chilsuitjo.back.notification.service.InAppNotificationService;
import com.chilsuitjo.back.notification.service.RenotifyWorker;
import com.chilsuitjo.back.notification.service.UnconfirmedWorker;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 미확인 작업자(K-11, 03 1-1 "미확인", #370 A-9·A-10). 실제 작업자·pipeline·DB로 돈다. 켠 종류는 기본값(하자 확인·종료 확인·거주 종료
 * 요청)이다. 결과는 이 테스트가 만든 호실의 행만 본다.
 */
@Import({TestcontainersConfiguration.class, UnconfirmedWorkerTest.FailingListener.class})
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false"
    })
@ActiveProfiles("test")
@RecordApplicationEvents
class UnconfirmedWorkerTest {

  private static final String REGION = "9999999988";
  private static final Set<UUID> FAIL_ROOMS = ConcurrentHashMap.newKeySet();

  @Autowired private UnconfirmedWorker worker;
  @Autowired private RenotifyWorker renotifyWorker;
  @Autowired private ResponseRequestRepository requests;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private InAppNotificationService inApp;
  @Autowired private EntityManagerFactory emf;
  @Autowired private ApplicationEvents events;

  private Instant now;
  private UUID room;
  private UUID tenantMember;
  private UUID landlord;
  private UUID repair;

  @TestConfiguration
  static class FailingListener {
    @Bean
    Listener unconfirmedTestListener() {
      return new Listener();
    }
  }

  /** 이벤트 리스너가 실패하면 미확인 전환·행동·알림이 모두 되돌아가는지 보려고 이 테스트 호실에서만 실패한다. */
  static class Listener {
    @EventListener
    void on(RequestUnconfirmed event) {
      if (FAIL_ROOMS.contains(event.roomRecordId())) {
        throw new IllegalStateException("테스트 리스너 실패");
      }
    }
  }

  @BeforeEach
  void setUp() {
    now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES (?, '테스트', '미확인동') ON CONFLICT DO NOTHING",
        REGION);
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '미확인 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room,
        REGION);
    tenantMember = member();
    seat("TENANT", tenantMember, "CONNECTED");
    landlord = seat("LANDLORD", member(), "CONNECTED");
    repair = repair();
  }

  @Test
  void 미확인_기한이_지난_하자_확인은_미확인이_되고_서버_행동_알림_이벤트가_한_트랜잭션에_남는다() {
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(row(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    assertThat(actions())
        .singleElement()
        .satisfies(a ->
            assertThat(a)
                .containsEntry("actor_key", "server")
                // 하자 확인은 요청이 가리키는 수리 건이 대상이다(#689)
                .containsEntry("repair_case_id", repair)
                .containsEntry("response_request_id", null)
                .containsEntry(
                    "idempotency_key", UnconfirmedKey.of(request, now.minusSeconds(60))));
    // repair 리스너가 같은 트랜잭션에서 하자 인정을 상대 미확인으로 바꾼다
    assertThat(defectAck()).isEqualTo("UNCONFIRMED");
    // 행동만 보고 어느 요청·종류·요청한 쪽인지 읽을 수 있다(decisions 2026-11-28 payload)
    assertThat(
            jdbc.queryForMap(
                "SELECT payload->>'responseRequestId' AS id, payload->>'kind' AS kind,"
                    + " payload->>'requestedBySide' AS side FROM record.action"
                    + " WHERE room_record_id = ? AND type = 'MARK_UNCONFIRMED'",
                room))
        .containsEntry("id", request.toString())
        .containsEntry("kind", "DEFECT_CONFIRM")
        .containsEntry("side", "TENANT");
    assertThat(notifications(tenantMember))
        .singleElement()
        .satisfies(n ->
            assertThat(n)
                .containsEntry("topic", "REQUEST_UNCONFIRMED")
                .containsEntry("target_kind", "REPAIR_CASE")
                .containsEntry("target_id", repair)
                // 목록이 그 요청의 혼자 진행 이유를 읽도록 요청을 함께 남긴다(#868)
                .containsEntry("response_request_id", request));
    // 연결한 상대가 답하지 않은 미확인은 이유가 UNCONFIRMED("72시간 동안 답이 오지 않았어요")다
    assertThat(inApp.list(tenantMember))
        .singleElement()
        .satisfies(n -> assertThat(n.soloReason()).isEqualTo(SoloReason.UNCONFIRMED));
    assertThat(events.stream(RequestUnconfirmed.class))
        .filteredOn(e -> e.roomRecordId().equals(room))
        .singleElement()
        .satisfies(e -> {
          assertThat(e.responseRequestId()).isEqualTo(request);
          assertThat(e.kind()).isEqualTo(RequestKind.DEFECT_CONFIRM);
          assertThat(e.target().kind()).isEqualTo(TargetKind.REPAIR_CASE);
          assertThat(e.requestedBySide()).isEqualTo(PartySide.TENANT);
        });
  }

  @Test
  void 연결_전_상대면_혼자_진행_이유는_아직_연결하지_않았어요다() {
    jdbc.update(
        "UPDATE party SET status = 'INVITED', member_id = NULL, connected_at = NULL WHERE id = ?",
        landlord);
    UUID request = request("CLOSE_CONFIRM", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(row(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "NOT_CONNECTED");
    // 종료 확인 미확인은 수리 건을 바꾸지 않고 대상도 응답 요청 그대로다(#370)
    assertThat(actions())
        .singleElement()
        .satisfies(a ->
            assertThat(a)
                .containsEntry("response_request_id", request)
                .containsEntry("repair_case_id", null));
    assertThat(defectAck()).isEqualTo("PENDING");
  }

  @Test
  void 연결_전_상대의_미확인_알림은_미확인_때_정한_이유를_목록에_담고_뒤에_연결해도_바뀌지_않는다() {
    jdbc.update(
        "UPDATE party SET status = 'INVITED', member_id = NULL, connected_at = NULL WHERE id = ?",
        landlord);
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(inApp.list(tenantMember))
        .singleElement()
        .satisfies(n -> {
          assertThat(n.topic()).isEqualTo("REQUEST_UNCONFIRMED");
          assertThat(n.soloReason()).isEqualTo(SoloReason.NOT_CONNECTED);
        });
    // 미확인 뒤에 연결해도 이유는 미확인 때 서버가 정한 값이다(지금 연결 상태로 다시 정하지 않음)
    jdbc.update(
        "UPDATE party SET status = 'CONNECTED', member_id = ?, connected_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        member(),
        landlord);
    assertThat(inApp.list(tenantMember))
        .singleElement()
        .satisfies(n -> assertThat(n.soloReason()).isEqualTo(SoloReason.NOT_CONNECTED));
    assertThat(row(request)).containsEntry("solo_reason", "NOT_CONNECTED");
  }

  @Test
  void 알림_목록은_미확인_알림이_늘어도_이유를_한_번에_읽어_문장_수가_그대로다() throws Exception {
    long none = StatementCounter.count(emf, () -> inApp.list(tenantMember));
    request("DEFECT_CONFIRM", now.minusSeconds(60));
    worker.runOnce(50);
    long one = StatementCounter.count(emf, () -> inApp.list(tenantMember));
    for (int i = 0; i < 4; i++) {
      jdbc.update(
          "INSERT INTO in_app_notification (id, room_record_id, member_id, kind, topic,"
              + " response_request_id, target_kind, target_id, expires_at, created_at, version)"
              + " SELECT ?, room_record_id, member_id, kind, topic, response_request_id,"
              + " target_kind, target_id, expires_at, created_at, 0 FROM in_app_notification"
              + " WHERE member_id = ? LIMIT 1",
          UUID.randomUUID(),
          tenantMember);
    }
    assertThat(inApp.list(tenantMember)).hasSize(5);
    long five = StatementCounter.count(emf, () -> inApp.list(tenantMember));

    // 미확인 알림이 있으면 이유를 읽는 문장 하나만 더하고(#868), 알림 수와 상관없이 그대로다(N+1 없음)
    assertThat(one).isEqualTo(none + 1);
    assertThat(five).isEqualTo(one);
  }

  @Test
  void 요청을_남기지_않은_예전_미확인_알림은_이유_없이_주제_문구로_남는다() {
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));
    worker.runOnce(50);
    // 이 칸이 생기기 전에 만든 알림(요청 ID 없음)과 같게 만든다
    jdbc.update(
        "UPDATE in_app_notification SET response_request_id = NULL WHERE member_id = ?",
        tenantMember);

    assertThat(inApp.list(tenantMember))
        .singleElement()
        .satisfies(n -> {
          assertThat(n.topic()).isEqualTo("REQUEST_UNCONFIRMED");
          assertThat(n.soloReason()).isNull();
        });
    assertThat(row(request)).containsEntry("solo_reason", "UNCONFIRMED");
  }

  @Test
  void 켜지_않은_종류와_기한_전_기한_없는_요청은_그대로_기다린다() {
    UUID correction = request("CORRECTION_CONFIRM", now.minusSeconds(60));
    UUID early = request("DEFECT_CONFIRM", now.plusSeconds(3600));
    UUID noDue = request("CLOSE_CONFIRM", null);

    worker.runOnce(50);

    assertThat(row(correction)).containsEntry("status", "WAITING");
    assertThat(row(early)).containsEntry("status", "WAITING");
    assertThat(row(noDue)).containsEntry("status", "WAITING");
    assertThat(actions()).isEmpty();
  }

  @Test
  void 두_번_돌려도_동시에_돌려도_기회당_한_번이다() throws Exception {
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));
    CountDownLatch go = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> runs = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        runs.add(
            pool.submit(() -> {
              go.await();
              return worker.runOnce(50);
            }));
      }
      go.countDown();
      for (Future<Integer> run : runs) {
        run.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
    worker.runOnce(50);

    assertThat(row(request)).containsEntry("status", "UNCONFIRMED");
    assertThat(actions()).hasSize(1);
    assertThat(notifications(tenantMember)).hasSize(1);
  }

  @Test
  void 리스너가_실패하면_미확인_전환_행동_알림이_모두_되돌아가고_다음에_다시_한다() {
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));
    FAIL_ROOMS.add(room);
    try {
      worker.runOnce(50);
      assertThat(row(request))
          .containsEntry("status", "WAITING")
          .containsEntry("solo_reason", null);
      assertThat(actions()).isEmpty();
      assertThat(notifications(tenantMember)).isEmpty();
      assertThat(defectAck()).isEqualTo("PENDING");
    } finally {
      FAIL_ROOMS.remove(room);
    }

    worker.runOnce(50);

    assertThat(row(request)).containsEntry("status", "UNCONFIRMED");
    assertThat(actions()).hasSize(1);
  }

  @Test
  void 공유를_그만둔_상대에게는_미확인을_만들지_않는다() {
    jdbc.update(
        "UPDATE party SET status = 'SHARING_STOPPED', sharing_stopped_at = ? WHERE id = ?",
        Timestamp.from(now.minusSeconds(30)),
        landlord);
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(row(request)).containsEntry("status", "WAITING");
  }

  @Test
  void 미확인_뒤_늦은_답은_받고_혼자_진행_이유는_남는다() {
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));
    worker.runOnce(50);

    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            s -> requests.findById(request).orElseThrow().answer(PartySide.LANDLORD));

    assertThat(row(request))
        .containsEntry("status", "ANSWERED")
        .containsEntry("solo_reason", "UNCONFIRMED");
  }

  @Test
  void 호실을_잠근_사이_미확인_기한이_다시_정해지면_잠근_뒤_확인이_옛_기회를_버린다() throws Exception {
    UUID request = request("DEFECT_CONFIRM", now.minusSeconds(60));
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<Integer> run =
          new TransactionTemplate(transactionManager)
              .execute(s -> {
                jdbc.queryForObject(
                    "SELECT id FROM room_record WHERE id = ? FOR UPDATE", UUID.class, room);
                Integer holder = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                Future<Integer> f = pool.submit(() -> worker.runOnce(50));
                waitUntilBlockedBy(holder);
                // 잠근 쪽이 기한을 앞으로 다시 정한다(고친 내용 다시 세기처럼): 작업자가 읽은 기한은 옛 기회다
                jdbc.update(
                    "UPDATE response_request SET unconfirmed_due_at = ? WHERE id = ?",
                    Timestamp.from(now.plus(Duration.ofHours(72))),
                    request);
                return f;
              });
      run.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    assertThat(row(request)).containsEntry("status", "WAITING");
    assertThat(actions()).isEmpty();
  }

  @Test
  void 문자를_끈_회원은_재통지_알림을_만든_시각부터_세어_기한이_지나면_미확인이_된다() {
    jdbc.update(
        "UPDATE member SET sms_enabled = false WHERE id = (SELECT member_id FROM party WHERE id = ?)",
        landlord);
    UUID request = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, repair_case_id, requested_by_side,
          status, first_notified_at, renotify_due_at, created_at, version)
        VALUES (?, ?, 'DEFECT_CONFIRM', ?, 'TENANT', 'WAITING', ?, ?, ?, 0)
        """,
        request,
        room,
        repair,
        Timestamp.from(now.minus(Duration.ofHours(49))),
        Timestamp.from(now.minusSeconds(3600)),
        Timestamp.from(now.minus(Duration.ofDays(3))));
    jdbc.update(
        """
        INSERT INTO notice (id, room_record_id, response_request_id, recipient_party_id, kind,
          channel, status, created_at, version)
        VALUES (?, ?, ?, ?, 'REQUEST', 'IN_APP', 'REQUESTED', ?, 0)
        """,
        UUID.randomUUID(),
        room,
        request,
        landlord,
        Timestamp.from(now.minus(Duration.ofHours(49))));

    renotifyWorker.runOnce(50);
    assertThat(row(request)).containsEntry("status", "WAITING");
    assertThat(row(request).get("unconfirmed_due_at")).isNotNull();
    // 24시간이 지났다고 친다
    jdbc.update(
        "UPDATE response_request SET unconfirmed_due_at = ? WHERE id = ?",
        Timestamp.from(now.minusSeconds(1)),
        request);

    worker.runOnce(50);

    assertThat(row(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "UNCONFIRMED");
  }

  // ---- 돕는 것 ----

  private void waitUntilBlockedBy(int holderPid) {
    for (int i = 0; i < 200; i++) {
      Integer n =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
              Integer.class,
              holderPid);
      if (n != null && n > 0) {
        return;
      }
      try {
        Thread.sleep(25);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }
    throw new AssertionError("작업자가 호실 잠금을 기다리지 않았어요");
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', true, CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID seat(String side, UUID memberId, String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        status);
    return id;
  }

  /** 수리 건과 첫 내용은 서로 가리켜(지연 외래 키) 한 트랜잭션에서 넣는다. */
  private UUID repair() {
    return new TransactionTemplate(transactionManager).execute(s -> insertRepair());
  }

  private UUID insertRepair() {
    UUID id = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '안방', '천장', 0, CURRENT_TIMESTAMP, 0)
        """,
        part,
        room);
    jdbc.update(
        """
        INSERT INTO repair_case (id, room_record_id, current_content_id, status, defect_ack,
          money_status, created_by_side, created_at, version)
        VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        content);
    jdbc.update(
        """
        INSERT INTO repair_content (id, room_record_id, repair_case_id, no, room_part_id, title,
          created_by_side, created_at)
        VALUES (?, ?, ?, 1, ?, '누수', 'TENANT', CURRENT_TIMESTAMP)
        """,
        content,
        room,
        id,
        part);
    return id;
  }

  /** 재통지가 닿아 미확인 기한이 정해진 기다림(입주일 고친 내용 확인만 대상이 호실 기록이고, 나머지는 이 수리 건). */
  private UUID request(String kind, Instant unconfirmedDue) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, repair_case_id, requested_by_side,
          status, first_notified_at, renotify_due_at, unconfirmed_due_at, created_at, version)
        VALUES (?, ?, ?, ?, 'TENANT', 'WAITING', ?, ?, ?, ?, 0)
        """,
        id,
        room,
        kind,
        kind.equals("CORRECTION_CONFIRM") ? null : repair,
        Timestamp.from(now.minus(Duration.ofHours(80))),
        Timestamp.from(now.minus(Duration.ofHours(32))),
        unconfirmedDue == null ? null : Timestamp.from(unconfirmedDue),
        Timestamp.from(now.minus(Duration.ofDays(4))));
    return id;
  }

  private Map<String, Object> row(UUID request) {
    return jdbc.queryForMap(
        "SELECT status, solo_reason, unconfirmed_due_at FROM response_request WHERE id = ?",
        request);
  }

  private List<Map<String, Object>> actions() {
    return jdbc.queryForList(
        "SELECT actor_key, idempotency_key, response_request_id, repair_case_id FROM record.action"
            + " WHERE room_record_id = ? AND type = 'MARK_UNCONFIRMED'",
        room);
  }

  private String defectAck() {
    return jdbc.queryForObject(
        "SELECT defect_ack FROM repair_case WHERE id = ?", String.class, repair);
  }

  private List<Map<String, Object>> notifications(UUID memberId) {
    return jdbc.queryForList(
        "SELECT topic, target_kind, target_id, response_request_id FROM in_app_notification"
            + " WHERE member_id = ? AND kind = 'INFO'",
        memberId);
  }
}
