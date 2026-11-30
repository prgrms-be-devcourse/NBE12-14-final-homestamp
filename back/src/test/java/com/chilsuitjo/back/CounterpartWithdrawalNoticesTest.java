package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.service.CounterpartWithdrawalNotices;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 상대 탈퇴 알림(06 KEEP-4b, #314 선행 계약 4): 연결된 남은 회원에게만, 건수·이름 없이 하나. */
class CounterpartWithdrawalNoticesTest extends SchemaTestSupport {

  @Autowired private CounterpartWithdrawalNotices notices;

  @Test
  void 연결된_남은_회원에게_대상_없는_호실_알림을_하나_남긴다() {
    UUID room = room();
    UUID tenant = member();
    UUID landlord = member();
    seat(room, PartySide.TENANT, tenant, "WITHDRAWN", null);
    seat(room, PartySide.LANDLORD, landlord, "CONNECTED", null);

    assertThat(notices.counterpartWithdrew(room, PartySide.TENANT)).isTrue();

    List<Map<String, Object>> rows = rows(landlord);
    assertThat(rows)
        .singleElement()
        .satisfies(row -> {
          assertThat(row)
              .containsEntry("kind", "INFO")
              .containsEntry("topic", "COUNTERPART_WITHDRAWN")
              .containsEntry("room_record_id", room)
              .containsEntry("target_kind", null)
              .containsEntry("group_count", null);
          assertThat(row.get("read_at")).isNull();
        });
    assertThat(rows(tenant)).isEmpty();
  }

  @Test
  void 공유를_그만둔_남은_회원도_받는다() {
    UUID room = room();
    UUID landlord = member();
    seat(room, PartySide.TENANT, member(), "WITHDRAWN", null);
    seat(room, PartySide.LANDLORD, landlord, "SHARING_STOPPED", "2026-11-20T00:00:00Z");

    assertThat(notices.counterpartWithdrew(room, PartySide.TENANT)).isTrue();
    assertThat(rows(landlord)).hasSize(1);
  }

  @Test
  void 함께_쓴_적_없는_자리와_이미_탈퇴한_자리에는_남기지_않는다() {
    for (String status : List.of("EMPTY", "NUMBER_ONLY", "INVITED", "REJECTED")) {
      UUID room = room();
      seat(room, PartySide.TENANT, member(), "WITHDRAWN", null);
      seat(room, PartySide.LANDLORD, null, status, null);
      assertThat(notices.counterpartWithdrew(room, PartySide.TENANT)).as(status).isFalse();
    }
    UUID both = room();
    UUID landlord = member();
    seat(both, PartySide.TENANT, member(), "WITHDRAWN", null);
    seat(both, PartySide.LANDLORD, landlord, "WITHDRAWN", null);
    assertThat(notices.counterpartWithdrew(both, PartySide.TENANT)).isFalse();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.in_app_notification WHERE topic = 'COUNTERPART_WITHDRAWN'",
                Integer.class))
        .isZero();
  }

  @Test
  void 탈퇴_중인_남은_회원에게는_남기지_않는다() {
    UUID room = room();
    UUID landlord = member();
    seat(room, PartySide.TENANT, member(), "WITHDRAWN", null);
    seat(room, PartySide.LANDLORD, landlord, "CONNECTED", null);
    jdbc.update(
        "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        landlord);

    assertThat(notices.counterpartWithdrew(room, PartySide.TENANT)).isFalse();
    assertThat(rows(landlord)).isEmpty();
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void 탈퇴_트랜잭션_밖에서_부르면_거절한다() {
    assertThatThrownBy(() -> notices.counterpartWithdrew(UUID.randomUUID(), PartySide.TENANT))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  private List<Map<String, Object>> rows(UUID memberId) {
    return jdbc.queryForList(
        "SELECT kind, topic, room_record_id, target_kind, group_count, read_at"
            + " FROM state.in_app_notification WHERE member_id = ?",
        memberId);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void seat(UUID room, PartySide side, UUID memberId, String status, String stoppedAt) {
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at,"
            + " sharing_stopped_at, created_at, version)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?::timestamptz, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side.name(),
        memberId,
        status,
        memberId == null ? null : java.sql.Timestamp.from(java.time.Instant.now()),
        stoppedAt);
  }
}
