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
 * 탈퇴 때 공개 시각을 채울 측({@link RoomWithdrawalService#revealSide}, #580). 상대가 지금 공유를 그만둔 채일 때만 탈퇴하는 측을
 * 준다. 실제 탈퇴 경로는 임시 막음(#314) 때문에 아직 이 호실에 닿지 않아 판단만 본다.
 */
class RoomWithdrawalRevealSideTest {

  private final UUID member = UUID.randomUUID();

  @Test
  void 상대가_공유를_그만둔_채면_탈퇴하는_측을_준다() {
    List<Party> seats =
        List.of(
            seat(PartySide.TENANT, member, PartyStatus.CONNECTED),
            seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.SHARING_STOPPED));

    assertThat(RoomWithdrawalService.revealSide(seats, member)).contains(PartySide.TENANT);
  }

  @Test
  void 상대가_공유_중이면_채우지_않는다() {
    // 보인 적 없는 머리는 초안이라 ①로 지운다(05 2-10)
    List<Party> seats =
        List.of(
            seat(PartySide.TENANT, member, PartyStatus.CONNECTED),
            seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.CONNECTED));

    assertThat(RoomWithdrawalService.revealSide(seats, member)).isEmpty();
  }

  @Test
  void 내가_그만둔_채_탈퇴하면_채우지_않는다() {
    // 그만둔 사람은 머리를 만들 수 없고(03 B), 그 뒤 기록은 지운다(decisions 2026-11-30 (라))
    List<Party> seats =
        List.of(
            seat(PartySide.TENANT, member, PartyStatus.SHARING_STOPPED),
            seat(PartySide.LANDLORD, UUID.randomUUID(), PartyStatus.CONNECTED));

    assertThat(RoomWithdrawalService.revealSide(seats, member)).isEmpty();
  }

  @Test
  void 상대가_연결된_적_없으면_채우지_않는다() {
    List<Party> seats =
        List.of(
            seat(PartySide.LANDLORD, member, PartyStatus.CONNECTED),
            seat(PartySide.TENANT, null, PartyStatus.INVITED));

    assertThat(RoomWithdrawalService.revealSide(seats, member)).isEmpty();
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
