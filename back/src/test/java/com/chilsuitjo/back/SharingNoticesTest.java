package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.service.SharingNotices;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공유 그만두기·다시 공유 알림(03 B·6-2, 06 CONS-3, #314 7308035785): 그만둔 사람에게 결과, 연결된 상대에게 상대 알림, 다시 공유는 상대에게
 * 하루 묶음. 모두 대상·건수 없는 호실 알림이다.
 */
class SharingNoticesTest extends SchemaTestSupport {

  @Autowired private SharingNotices notices;

  @Test
  void 그만두면_나에게_결과를_상대에게_상대_알림을_남긴다() {
    UUID room = room();
    UUID tenant = member();
    UUID landlord = member();
    UUID stopped = seat(room, PartySide.TENANT, tenant, "SHARING_STOPPED", "2026-11-20T00:00:00Z");
    seat(room, PartySide.LANDLORD, landlord, "CONNECTED", null);

    assertThat(notices.sharingStopped(room, stopped)).isEqualTo(2);

    assertThat(rows(tenant))
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("kind", "INFO")
                .containsEntry("topic", "SHARING_STOPPED")
                .containsEntry("room_record_id", room)
                .containsEntry("target_kind", null)
                .containsEntry("group_count", null));
    assertThat(rows(landlord))
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("topic", "COUNTERPART_SHARING_STOPPED")
                .containsEntry("target_kind", null)
                .containsEntry("group_count", null));
  }

  @Test
  void 상대도_그만둔_회원이면_받는다() {
    UUID room = room();
    UUID landlord = member();
    UUID stopped =
        seat(room, PartySide.TENANT, member(), "SHARING_STOPPED", "2026-11-21T00:00:00Z");
    seat(room, PartySide.LANDLORD, landlord, "SHARING_STOPPED", "2026-11-20T00:00:00Z");

    assertThat(notices.sharingStopped(room, stopped)).isEqualTo(2);
    assertThat(rows(landlord))
        .extracting(row -> row.get("topic"))
        .containsExactly("COUNTERPART_SHARING_STOPPED");
  }

  @Test
  void 상대가_회원이_아니면_결과_알림만_남긴다() {
    UUID room = room();
    UUID tenant = member();
    UUID stopped = seat(room, PartySide.TENANT, tenant, "SHARING_STOPPED", "2026-11-20T00:00:00Z");
    seat(room, PartySide.LANDLORD, null, "INVITED", null);

    assertThat(notices.sharingStopped(room, stopped)).isEqualTo(1);
    assertThat(rows(tenant)).extracting(row -> row.get("topic")).containsExactly("SHARING_STOPPED");
  }

  @Test
  void 공유_중단이_아닌_자리로_부르면_되돌린다() {
    UUID room = room();
    UUID connected = seat(room, PartySide.TENANT, member(), "CONNECTED", null);
    seat(room, PartySide.LANDLORD, member(), "CONNECTED", null);

    assertThatThrownBy(() -> notices.sharingStopped(room, connected))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> notices.sharingStopped(room, UUID.randomUUID()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 다시_공유하면_상대에게만_하루_묶음으로_남긴다() {
    UUID room = room();
    UUID tenant = member();
    UUID landlord = member();
    UUID resumed = seat(room, PartySide.TENANT, tenant, "CONNECTED", null);
    seat(room, PartySide.LANDLORD, landlord, "CONNECTED", null);

    assertThat(notices.sharingResumed(room, resumed)).isTrue();
    assertThat(notices.sharingResumed(room, resumed)).isTrue();

    assertThat(rows(tenant)).isEmpty();
    assertThat(rows(landlord))
        .singleElement()
        .satisfies(row ->
            assertThat(row)
                .containsEntry("kind", "INFO")
                .containsEntry("topic", "COUNTERPART_SHARING_RESUMED")
                .containsEntry("target_kind", null)
                .containsEntry("group_count", 2));
  }

  @Test
  void 다시_공유한_상대가_공유_중단이거나_탈퇴_중이면_남기지_않는다() {
    UUID room = room();
    UUID landlord = member();
    UUID resumed = seat(room, PartySide.TENANT, member(), "CONNECTED", null);
    seat(room, PartySide.LANDLORD, landlord, "CONNECTED", null);
    jdbc.update(
        "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        landlord);
    assertThat(notices.sharingResumed(room, resumed)).isFalse();

    UUID stillStopped =
        seat(room(), PartySide.TENANT, member(), "SHARING_STOPPED", "2026-11-20T00:00:00Z");
    assertThatThrownBy(() -> notices.sharingResumed(roomOf(stillStopped), stillStopped))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void 저장_트랜잭션_밖에서_부르면_거절한다() {
    assertThatThrownBy(() -> notices.sharingStopped(UUID.randomUUID(), UUID.randomUUID()))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> notices.sharingResumed(UUID.randomUUID(), UUID.randomUUID()))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  private List<Map<String, Object>> rows(UUID memberId) {
    return jdbc.queryForList(
        "SELECT kind, topic, room_record_id, target_kind, group_count"
            + " FROM state.in_app_notification WHERE member_id = ?",
        memberId);
  }

  private UUID roomOf(UUID partyId) {
    return jdbc.queryForObject(
        "SELECT room_record_id FROM state.party WHERE id = ?", UUID.class, partyId);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID seat(UUID room, PartySide side, UUID memberId, String status, String stoppedAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at,"
            + " sharing_stopped_at, created_at, version)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?::timestamptz, CURRENT_TIMESTAMP, 0)",
        id,
        room,
        side.name(),
        memberId,
        status,
        memberId == null ? null : Timestamp.from(Instant.now()),
        stoppedAt);
    return id;
  }
}
