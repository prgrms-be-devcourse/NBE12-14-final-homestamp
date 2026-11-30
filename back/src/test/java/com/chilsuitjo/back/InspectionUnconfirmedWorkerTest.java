package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.rule.UnconfirmedKey;
import com.chilsuitjo.back.notification.service.UnconfirmedWorker;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 점검 확인을 켠 미확인 작업자(#460): 실제 작업자·pipeline·기다림·DB로 요청 미확인 → 행동(대상 점검) → inspection 리스너의 항목 표시·자동 잠금이
 * 한 트랜잭션에 남는지 본다. 운영 기본값은 꺼짐이고 켠 종류에도 점검 확인은 없다(여기서만 켬). 시간 경과는 저장된 기한을 지난 시각으로 두어 흉내 낸다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false",
      "app.wait.unconfirmed-worker.kinds=INSPECTION_CONFIRM"
    })
@ActiveProfiles("test")
class InspectionUnconfirmedWorkerTest {

  private static final String REGION = "9999999987";

  @Autowired private UnconfirmedWorker worker;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbc;

  private Instant now;
  private UUID room;
  private UUID tenantMember;
  private UUID part;

  @BeforeEach
  void setUp() {
    now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES (?, '테스트', '점검미확인동') ON CONFLICT DO NOTHING",
        REGION);
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '점검 미확인 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room,
        REGION);
    tenantMember = member();
    seat("TENANT", tenantMember);
    seat("LANDLORD", member());
    part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '안방', '천장', 0, CURRENT_TIMESTAMP, 0)
        """,
        part,
        room);
  }

  @Test
  void 기준_측_방향이_미확인이_되면_항목이_상대_미확인이_되고_점검이_잠긴다() {
    UUID inspection = inspection();
    UUID answered = item(inspection, "TENANT", "ACK");
    UUID waiting = item(inspection, "TENANT", "PENDING");
    Instant due = now.minusSeconds(60);
    UUID request = request(inspection, "TENANT", due);

    assertThat(worker.runOnce(50)).isEqualTo(1);

    assertThat(requestRow(request))
        .containsEntry("status", "UNCONFIRMED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    assertThat(itemStatus(answered)).isEqualTo("ACK");
    assertThat(itemStatus(waiting)).isEqualTo("UNCONFIRMED");
    assertThat(jdbc.queryForMap("SELECT * FROM inspection WHERE id = ?", inspection))
        .containsEntry("status", "LOCKED")
        .containsEntry("lock_reason", "ALL_RESOLVED");
    // 행동 대상은 점검이고 어느 요청인지는 payload에 있다(decisions 2026-11-28). 잠금은 딸린 서버 행동
    List<Map<String, Object>> actions =
        jdbc.queryForList(
            "SELECT type, actor_key, idempotency_key, inspection_id, response_request_id,"
                + " payload->>'responseRequestId' AS rr, payload->>'kind' AS kind,"
                + " payload->>'requestedBySide' AS side"
                + " FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
            room);
    assertThat(actions).extracting(a -> a.get("type")).containsExactly("MARK_UNCONFIRMED", "LOCK");
    assertThat(actions.getFirst())
        .containsEntry("actor_key", "server")
        .containsEntry("idempotency_key", UnconfirmedKey.of(request, due))
        .containsEntry("inspection_id", inspection)
        .containsEntry("rr", request.toString())
        .containsEntry("kind", "INSPECTION_CONFIRM")
        .containsEntry("side", "TENANT");
    assertThat(actions.getFirst().get("response_request_id")).isNull();
    assertThat(actions.get(1)).containsEntry("inspection_id", inspection);
    // 요청한 측 회원에게 미확인 알림이 간다(#499 그대로, 대상은 점검)
    assertThat(
            jdbc.queryForList(
                "SELECT topic, target_kind FROM in_app_notification"
                    + " WHERE member_id = ? AND kind = 'INFO'",
                tenantMember))
        .singleElement()
        .satisfies(n ->
            assertThat(n)
                .containsEntry("topic", "REQUEST_UNCONFIRMED")
                .containsEntry("target_kind", "INSPECTION"));

    // 같은 기회는 다시 하지 않는다
    assertThat(worker.runOnce(50)).isZero();
  }

  @Test
  void 반대_방향에_확인_기다림이_남으면_항목만_표시하고_잠그지_않는다() {
    UUID inspection = inspection();
    UUID tenantItem = item(inspection, "TENANT", "PENDING");
    UUID landlordItem = item(inspection, "LANDLORD", "PENDING");
    request(inspection, "TENANT", now.minusSeconds(60));

    assertThat(worker.runOnce(50)).isEqualTo(1);

    assertThat(itemStatus(tenantItem)).isEqualTo("UNCONFIRMED");
    assertThat(itemStatus(landlordItem)).isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM inspection WHERE id = ?", String.class, inspection))
        .isEqualTo("REQUESTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE room_record_id = ? AND type = 'LOCK'",
                Long.class,
                room))
        .isZero();
  }

  // ---- 도우미 ----

  private UUID inspection() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO inspection (id, room_record_id, kind, author_side, status, created_at, version)
        VALUES (?, ?, 'MOVE_IN', 'TENANT', 'REQUESTED', ?, 0)
        """,
        id,
        room,
        Timestamp.from(now.minus(Duration.ofDays(5))));
    return id;
  }

  /** 항목과 첫 판은 서로 가리켜(지연 외래 키) 한 트랜잭션에서 넣는다. */
  private UUID item(UUID inspection, String addedBy, String status) {
    return new TransactionTemplate(transactionManager)
        .execute(s -> {
          UUID id = UUID.randomUUID();
          UUID version = UUID.randomUUID();
          jdbc.update(
              """
              INSERT INTO inspection_item (id, room_record_id, inspection_id, current_version_id,
                status, added_by_side, created_at, version)
              VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)
              """,
              id,
              room,
              inspection,
              version,
              status,
              addedBy);
          jdbc.update(
              """
              INSERT INTO inspection_item_version (id, room_record_id, inspection_item_id, no,
                room_part_id, description, created_at)
              VALUES (?, ?, ?, 1, ?, '벽지 찢어짐', CURRENT_TIMESTAMP)
              """,
              version,
              room,
              id,
              part);
          return id;
        });
  }

  /** 재통지가 닿아 미확인 기한이 정해진 점검 확인 기다림. */
  private UUID request(UUID inspection, String requestedBy, Instant unconfirmedDue) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, inspection_id, requested_by_side,
          status, first_notified_at, renotify_due_at, unconfirmed_due_at, created_at, version)
        VALUES (?, ?, 'INSPECTION_CONFIRM', ?, ?, 'WAITING', ?, ?, ?, ?, 0)
        """,
        id,
        room,
        inspection,
        requestedBy,
        Timestamp.from(now.minus(Duration.ofHours(80))),
        Timestamp.from(now.minus(Duration.ofHours(32))),
        Timestamp.from(unconfirmedDue),
        Timestamp.from(now.minus(Duration.ofDays(4))));
    return id;
  }

  private Map<String, Object> requestRow(UUID request) {
    return jdbc.queryForMap(
        "SELECT status, solo_reason FROM response_request WHERE id = ?", request);
  }

  private String itemStatus(UUID item) {
    return jdbc.queryForObject(
        "SELECT status FROM inspection_item WHERE id = ?", String.class, item);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', true, CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void seat(String side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side,
        memberId);
  }
}
