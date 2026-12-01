package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.service.ConnectionFollowUp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 연결 뒤 이어지는 일(06 LINK-1g, #532 (가)): 초대한 쪽이 연결된 회원이면 대상 없는 호실 알림 하나, 문자 없음. */
class ConnectionFollowUpTest extends SchemaTestSupport {

  @Autowired private ConnectionFollowUp followUp;
  @Autowired private ActionRequestContext requestContext;

  /** 연결 저장 안처럼 행동 시각 창구를 열고 부른다(돈 요청 공개 시각이 그 시각을 씀, #471). */
  private boolean connect(UUID room, UUID party) {
    return RequestContextTestSupport.within(
        requestContext, java.time.Instant.now(), () -> followUp.onConnected(room, party));
  }

  @Test
  void 연결하면_초대한_쪽에_대상_없는_호실_알림을_하나_남긴다() {
    for (PartySide connectedSide : PartySide.values()) {
      UUID room = room();
      UUID inviter = member();
      UUID joiner = member();
      PartySide inviterSide =
          connectedSide == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
      seat(room, inviterSide, inviter, "CONNECTED", null);
      UUID party = seat(room, connectedSide, joiner, "CONNECTED", null);

      assertThat(connect(room, party)).as(connectedSide.name()).isTrue();

      assertThat(rows(inviter))
          .singleElement()
          .satisfies(row -> {
            assertThat(row)
                .containsEntry("kind", "INFO")
                .containsEntry("topic", "COUNTERPART_CONNECTED")
                .containsEntry("room_record_id", room)
                .containsEntry("target_kind", null);
            assertThat(row.get("read_at")).isNull();
          });
      assertThat(rows(joiner)).isEmpty();
    }
  }

  @Test
  void 공유를_그만둔_초대한_쪽도_받는다() {
    UUID room = room();
    UUID inviter = member();
    seat(room, PartySide.LANDLORD, inviter, "SHARING_STOPPED", "2026-11-20T00:00:00Z");
    UUID party = seat(room, PartySide.TENANT, member(), "CONNECTED", null);

    assertThat(connect(room, party)).isTrue();
    assertThat(rows(inviter)).hasSize(1);
  }

  @Test
  void 초대한_쪽이_탈퇴했거나_탈퇴_중이면_남기지_않는다() {
    UUID gone = room();
    seat(gone, PartySide.LANDLORD, member(), "WITHDRAWN", null);
    UUID party = seat(gone, PartySide.TENANT, member(), "CONNECTED", null);
    assertThat(connect(gone, party)).isFalse();

    UUID leaving = room();
    UUID inviter = member();
    seat(leaving, PartySide.LANDLORD, inviter, "CONNECTED", null);
    UUID joined = seat(leaving, PartySide.TENANT, member(), "CONNECTED", null);
    jdbc.update(
        "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        inviter);
    assertThat(connect(leaving, joined)).isFalse();
    assertThat(rows(inviter)).isEmpty();
  }

  @Test
  void 연결되지_않은_자리나_다른_호실의_자리면_거절한다() {
    UUID room = room();
    seat(room, PartySide.LANDLORD, member(), "CONNECTED", null);
    UUID invited = seat(room, PartySide.TENANT, null, "INVITED", null);
    assertThatThrownBy(() -> connect(room, invited)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> followUp.onConnected(room, UUID.randomUUID()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void 연결_트랜잭션_밖에서_부르면_거절한다() {
    assertThatThrownBy(() -> followUp.onConnected(UUID.randomUUID(), UUID.randomUUID()))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  private List<Map<String, Object>> rows(UUID memberId) {
    return jdbc.queryForList(
        "SELECT kind, topic, room_record_id, target_kind, read_at"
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

  private UUID seat(UUID room, PartySide side, UUID memberId, String status, String stoppedAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, member_id, status, connected_at,"
            + " sharing_stopped_at, invite_phone, created_at, version)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?::timestamptz, ?, CURRENT_TIMESTAMP, 0)",
        id,
        room,
        side.name(),
        memberId,
        status,
        memberId == null ? null : java.sql.Timestamp.from(java.time.Instant.now()),
        stoppedAt,
        "INVITED".equals(status) ? "01000000000" : null);
    return id;
  }
}
