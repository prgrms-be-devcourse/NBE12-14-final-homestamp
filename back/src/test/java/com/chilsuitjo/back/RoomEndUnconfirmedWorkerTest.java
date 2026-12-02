package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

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

/**
 * 거주 종료 요청을 켠 미확인 작업자(#370 A-10): 실제 작업자·pipeline·기다림·DB로 요청 미확인 → 행동 → room 리스너의 거주 종료 적용(딸린 서버
 * {@code MOVE_OUT})이 한 트랜잭션에 남는지 본다. 운영 기본값은 꺼짐이고 켠 종류에도 거주 종료 요청은 없다(여기서만 켬). 시간 경과는 저장된 기한을 지난
 * 시각으로 두어 흉내 낸다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false",
      "app.wait.unconfirmed-worker.kinds=END_REQUEST",
      // room이 읽는 기다림(WaitQuery·WaitService)도 실제 DB 구현으로(가짜는 작업자가 바꾼 요청 행을 모른다)
      "test.notification.wait-service=jpa"
    })
@ActiveProfiles("test")
class RoomEndUnconfirmedWorkerTest {

  private static final String REGION = "9999999986";

  @Autowired private UnconfirmedWorker worker;
  @Autowired private JdbcTemplate jdbc;

  private Instant now;
  private UUID room;
  private UUID landlordMember;

  @BeforeEach
  void setUp() {
    now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES (?, '테스트', '종료미확인동') ON CONFLICT DO NOTHING",
        REGION);
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '종료 미확인 호실', 'LIVING', 'LANDLORD', CURRENT_TIMESTAMP, 0)
        """,
        room,
        REGION);
    landlordMember = member();
    seat("LANDLORD", landlordMember);
    seat("TENANT", member());
  }

  @Test
  void A_10_집주인_측_거주_종료_요청이_미확인이_되면_같은_트랜잭션에서_거주_종료가_적용된다() {
    UUID request = endRequest("LANDLORD", now.minusSeconds(60));

    worker.runOnce(50);

    // 미확인으로 바뀐 뒤 거주 종료가 같은 트랜잭션에서 그 요청을 "거주 종료로 닫힘"으로 닫는다(A-10 (3))
    assertThat(requestRow(request))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "ROOM_ENDED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    Map<String, Object> roomRow =
        jdbc.queryForMap(
            "SELECT status, ended_at, autoclose_due_at FROM room_record WHERE id = ?", room);
    assertThat(roomRow).containsEntry("status", "ENDED");

    List<Map<String, Object>> actions = actions();
    assertThat(actions)
        .extracting(a -> a.get("type"))
        .containsExactly("MARK_UNCONFIRMED", "MOVE_OUT");
    Map<String, Object> moveOut = actions.get(1);
    assertThat(moveOut)
        .containsEntry("actor_key", "server")
        .containsEntry("actor_side", null)
        .containsEntry("solo_reason", "UNCONFIRMED")
        .containsEntry("response_request_payload", request.toString())
        .containsEntry("request_id", actions.get(0).get("request_id"));
    // 거주 종료 시각은 작업자 처리 시각(행동 시각)이고 저장된 미확인 기한과는 다르다
    assertThat(((Timestamp) roomRow.get("ended_at")).toInstant())
        .isEqualTo(((Timestamp) moveOut.get("created_at")).toInstant())
        .isNotEqualTo(now.minusSeconds(60));
    assertThat(notifications(landlordMember)).containsExactly("REQUEST_UNCONFIRMED");
    // 미확인 뒤 적용도 거주 종료 안내를 양쪽에 남긴다(#821)
    assertThat(residenceEndedNotices()).isEqualTo(2);
  }

  @Test
  void 두_번_돌려도_거주_종료는_한_번이다() {
    endRequest("LANDLORD", now.minusSeconds(60));

    worker.runOnce(50);
    worker.runOnce(50);

    assertThat(actions())
        .extracting(a -> a.get("type"))
        .containsExactly("MARK_UNCONFIRMED", "MOVE_OUT");
    assertThat(residenceEndedNotices()).isEqualTo(2);
  }

  @Test
  void 기한_전이면_거주_중_그대로다() {
    UUID request = endRequest("LANDLORD", now.plus(Duration.ofHours(1)));

    worker.runOnce(50);

    assertThat(requestRow(request)).containsEntry("status", "WAITING");
    assertThat(
            jdbc.queryForObject("SELECT status FROM room_record WHERE id = ?", String.class, room))
        .isEqualTo("LIVING");
    assertThat(actions()).isEmpty();
  }

  @Test
  void 이미_거주_종료된_호실이면_다시_거주_종료하지_않고_요청은_그대로다() {
    // 원래 거주 종료가 요청을 닫아 생기지 않는 상태(기록이 어긋남): 작업자의 잠근 뒤 확인이나 리스너가 막고 아무것도 쓰지 않는다
    Timestamp endedAt = Timestamp.from(now.minus(Duration.ofDays(1)));
    jdbc.update(
        "UPDATE room_record SET status = 'ENDED', ended_at = ?, autoclose_due_at = ? WHERE id = ?",
        endedAt,
        Timestamp.from(now.plus(Duration.ofDays(89))),
        room);
    UUID request = endRequest("LANDLORD", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(requestRow(request)).containsEntry("status", "WAITING");
    assertThat(
            jdbc.queryForObject(
                "SELECT ended_at FROM room_record WHERE id = ?", Timestamp.class, room))
        .isEqualTo(endedAt);
    assertThat(actions()).isEmpty();
  }

  @Test
  void 상대가_공유를_그만둬도_거주_종료_요청은_미확인이_되고_거주_종료가_적용된다() {
    // 거주 종료 요청은 그만둔 사람도 답하는 예외라(03 B, #621 RequestReach.blockedBySharingStop) 건너뛰지 않는다
    jdbc.update(
        "UPDATE party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        Timestamp.from(now.minus(Duration.ofDays(1))),
        room);
    UUID request = endRequest("LANDLORD", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(requestRow(request))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "ROOM_ENDED")
        .containsEntry("solo_reason", "UNCONFIRMED");
    assertThat(
            jdbc.queryForObject("SELECT status FROM room_record WHERE id = ?", String.class, room))
        .isEqualTo("ENDED");
    assertThat(actions())
        .extracting(x -> x.get("type"))
        .containsExactly("MARK_UNCONFIRMED", "MOVE_OUT");
  }

  @Test
  void 기록이_어긋나_적용할_수_없으면_미확인_전환_행동_알림이_모두_되돌아간다() {
    // 가장 최근 거주 종료 요청이 세입자 측이다(집주인 측 요청이 아님): 리스너가 거절해 전부 되돌아간다
    UUID request = endRequest("TENANT", now.minusSeconds(60));

    worker.runOnce(50);

    assertThat(requestRow(request))
        .containsEntry("status", "WAITING")
        .containsEntry("solo_reason", null);
    assertThat(
            jdbc.queryForObject("SELECT status FROM room_record WHERE id = ?", String.class, room))
        .isEqualTo("LIVING");
    assertThat(actions()).isEmpty();
    assertThat(notifications(landlordMember)).isEmpty();
    assertThat(residenceEndedNotices()).isZero();
  }

  // ---- 돕는 것 ----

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

  /** 재통지가 닿아 미확인 기한이 정해진 거주 종료 요청(대상은 호실 기록 자체라 대상 칸이 비어 있음). */
  private UUID endRequest(String requestedBySide, Instant unconfirmedDue) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,
          first_notified_at, renotify_due_at, unconfirmed_due_at, created_at, version)
        VALUES (?, ?, 'END_REQUEST', ?, 'WAITING', ?, ?, ?, ?, 0)
        """,
        id,
        room,
        requestedBySide,
        Timestamp.from(now.minus(Duration.ofHours(80))),
        Timestamp.from(now.minus(Duration.ofHours(32))),
        Timestamp.from(unconfirmedDue),
        Timestamp.from(now.minus(Duration.ofDays(4))));
    return id;
  }

  private Map<String, Object> requestRow(UUID request) {
    return jdbc.queryForMap(
        "SELECT status, solo_reason, closed_reason FROM response_request WHERE id = ?", request);
  }

  private List<Map<String, Object>> actions() {
    return jdbc.queryForList(
        "SELECT type, actor_key, actor_side, request_id, created_at,"
            + " payload->>'solo_reason' AS solo_reason,"
            + " payload->>'responseRequestId' AS response_request_payload"
            + " FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
        room);
  }

  private int residenceEndedNotices() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM in_app_notification WHERE room_record_id = ? AND topic = 'RESIDENCE_ENDED'",
        Integer.class,
        room);
  }

  private List<String> notifications(UUID memberId) {
    return jdbc.queryForList(
        "SELECT topic FROM in_app_notification WHERE member_id = ? AND kind = 'INFO'",
        String.class,
        memberId);
  }
}
