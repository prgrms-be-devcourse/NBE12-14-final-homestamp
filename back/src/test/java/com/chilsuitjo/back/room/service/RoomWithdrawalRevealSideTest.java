package com.chilsuitjo.back.room.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.rule.PartyStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 탈퇴 때 공개 시각을 채울 자리({@link RoomWithdrawalService#revealingSeat}, #580). 상대가 지금 공유를 그만둔 채일 때만 탈퇴하는
 * 자리를 준다. 판단만 보고, 실제 탈퇴 경로에서 공개 시각이 채워지는 것은 {@code SharingStopFlowTest}가 본다.
 */
class RoomWithdrawalRevealSideTest {

  private final UUID member = UUID.randomUUID();

  @Test
  void 상대가_공유를_그만둔_채면_탈퇴하는_자리를_준다() {
    Party mine = seat(PartySide.TENANT, member, PartyStatus.CONNECTED);
    List<Party> seats =
        List.of(mine, seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.SHARING_STOPPED));

    assertThat(RoomWithdrawalService.revealingSeat(seats, member)).containsSame(mine);
  }

  @Test
  void 둘_다_그만둔_채_탈퇴해도_탈퇴하는_자리를_준다() {
    // 탈퇴자 자신의 중단 시각은 구현이 탈퇴 기준 시각으로 받아, 그 뒤 기록은 채우지 않는다(ShownOnWithdrawal)
    Party mine = seat(PartySide.TENANT, member, PartyStatus.SHARING_STOPPED);
    List<Party> seats =
        List.of(mine, seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.SHARING_STOPPED));

    assertThat(RoomWithdrawalService.revealingSeat(seats, member)).containsSame(mine);
  }

  @Test
  void 상대가_공유_중이면_채우지_않는다() {
    // 보인 적 없는 머리는 초안이라 ①로 지운다(05 2-10)
    List<Party> seats =
        List.of(
            seat(PartySide.TENANT, member, PartyStatus.CONNECTED),
            seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.CONNECTED));

    assertThat(RoomWithdrawalService.revealingSeat(seats, member)).isEmpty();
  }

  @Test
  void 나만_그만둔_채_탈퇴하면_채우지_않는다() {
    // 내가 그만둔 뒤 남긴 기록은 지우고(decisions 2026-11-30 (라)), 그전 기록은 상대가 공유 중이라 이미 보였다
    List<Party> seats =
        List.of(
            seat(PartySide.TENANT, member, PartyStatus.SHARING_STOPPED),
            seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.CONNECTED));

    assertThat(RoomWithdrawalService.revealingSeat(seats, member)).isEmpty();
  }

  @Test
  void 상대가_연결된_적_없으면_채우지_않는다() {
    List<Party> seats =
        List.of(
            seat(PartySide.LANDLORD, member, PartyStatus.CONNECTED),
            seat(PartySide.TENANT, null, PartyStatus.INVITED));

    assertThat(RoomWithdrawalService.revealingSeat(seats, member)).isEmpty();
  }

  private static Party seat(PartySide side, UUID memberId, PartyStatus status) {
    Party party = mock(Party.class);
    when(party.getSide()).thenReturn(side);
    when(party.getMemberId()).thenReturn(memberId);
    when(party.getStatus()).thenReturn(status);
    when(party.isOccupied())
        .thenReturn(status == PartyStatus.CONNECTED || status == PartyStatus.SHARING_STOPPED);
    return party;
  }
}
