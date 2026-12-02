package com.chilsuitjo.back.room.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.room.dto.WithdrawalImpact;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 탈퇴하면 영향받는 호실(06 KEEP-4e, #461). 진짜 DB를 읽는다. */
class JpaRoomWithdrawalImpactTest extends RoomReadersTestSupport {

  @Autowired private RoomQueryService service;

  @Test
  void KEEP_4e_세_호실_중_두_호실에_세입자가_연결됐다() {
    UUID me = member(true);
    UUID first = sharedRoom(me, member(true), "CONNECTED");
    UUID second = sharedRoom(me, member(true), "CONNECTED");
    soloRoom(me, "INVITED");

    WithdrawalImpact impact = service.withdrawalImpact(me);

    assertThat(impact.sharedRoomIds()).containsExactlyInAnyOrder(first, second);
    assertThat(impact.counterparts()).isEqualTo(2);
    assertThat(impact.soloRooms()).isEqualTo(1);
    assertThat(impact.deletedOnBothWithdrawn()).isZero();
  }

  @Test
  void 같은_상대가_두_호실에_있으면_한_명으로_센다() {
    UUID me = member(true);
    UUID tenant = member(true);
    sharedRoom(me, tenant, "CONNECTED");
    sharedRoom(me, tenant, "SHARING_STOPPED");

    WithdrawalImpact impact = service.withdrawalImpact(me);

    assertThat(impact.sharedRoomIds()).hasSize(2);
    assertThat(impact.counterparts()).isEqualTo(1);
  }

  @Test
  void 상대가_이미_탈퇴한_호실은_양쪽_다_탈퇴에만_센다() {
    UUID me = member(true);
    sharedRoom(me, member(true), "WITHDRAWN");

    WithdrawalImpact impact = service.withdrawalImpact(me);

    assertThat(impact.deletedOnBothWithdrawn()).isEqualTo(1);
    assertThat(impact.sharedRoomIds()).isEmpty();
    assertThat(impact.unsettledSharedRoomIds()).isEmpty();
    assertThat(impact.counterparts()).isZero();
    assertThat(impact.soloRooms()).isZero();
  }

  @Test
  void 합류_전_기록은_혼자_쓴_기록에만_센다() {
    UUID me = member(true);
    UUID joinedInto = sharedRoom(member(true), me, "CONNECTED");
    // 서비스 검사로 생기지 않지만, 연결 시각이 있어도 합류 전 기록이면 혼자 쓴 기록이다
    UUID away = sharedRoom(me, member(true), "CONNECTED");
    jdbc.update(
        "UPDATE state.room_record SET joined_into_id = ?, joined_at = CURRENT_TIMESTAMP WHERE id = ?",
        joinedInto,
        away);

    WithdrawalImpact impact = service.withdrawalImpact(me);

    assertThat(impact.soloRooms()).isEqualTo(1);
    assertThat(impact.sharedRoomIds()).containsExactly(joinedInto);
    assertThat(impact.counterparts()).isEqualTo(1);
  }

  @Test
  void 정산_완료_호실은_공동_기록이지만_진행_중_범위에서_빠진다() {
    UUID me = member(true);
    UUID living = sharedRoom(me, member(true), "CONNECTED");
    UUID settled = room("SETTLED");
    party(settled, "TENANT", me, "CONNECTED", null);
    party(settled, "LANDLORD", member(true), "CONNECTED", null);
    connectedOnce(settled);

    WithdrawalImpact impact = service.withdrawalImpact(me);

    assertThat(impact.sharedRoomIds()).containsExactlyInAnyOrder(living, settled);
    assertThat(impact.unsettledSharedRoomIds()).containsExactly(living);
  }

  @Test
  void 내가_공유를_그만둔_호실도_센다() {
    UUID me = member(true);
    UUID room = room("LIVING");
    party(room, "TENANT", me, "SHARING_STOPPED", Instant.parse("2026-11-01T00:00:00Z"));
    party(room, "LANDLORD", member(true), "CONNECTED", null);
    connectedOnce(room);

    assertThat(service.withdrawalImpact(me).sharedRoomIds()).containsExactly(room);
  }

  @Test
  void 당사자인_호실이_없으면_모두_0() {
    assertThat(service.withdrawalImpact(member(true)))
        .isEqualTo(new WithdrawalImpact(java.util.List.of(), java.util.List.of(), 0, 0, 0, 0, 0));
  }

  /** 내가 집주인으로 만들고 세입자가 연결된 적 있는 호실. 세입자 자리는 지금 {@code tenantStatus}다. */
  private UUID sharedRoom(UUID landlord, UUID tenant, String tenantStatus) {
    UUID room = room("LIVING");
    party(room, "LANDLORD", landlord, "CONNECTED", null);
    party(
        room,
        "TENANT",
        tenant,
        tenantStatus,
        tenantStatus.equals("SHARING_STOPPED") ? Instant.parse("2026-11-01T00:00:00Z") : null);
    connectedOnce(room);
    return room;
  }

  /** 내가 집주인으로 만들었고 세입자가 연결된 적 없는 호실. */
  private UUID soloRoom(UUID landlord, String tenantStatus) {
    UUID room = room("LIVING");
    party(room, "LANDLORD", landlord, "CONNECTED", null);
    party(room, "TENANT", null, tenantStatus, null);
    return room;
  }

  private void connectedOnce(UUID room) {
    jdbc.update(
        "UPDATE state.room_record SET counterpart_first_connected_at = CURRENT_TIMESTAMP"
            + " WHERE id = ?",
        room);
  }
}
