package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.dto.WithdrawPreview;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.member.service.MemberQueryService;
import com.chilsuitjo.back.room.dto.WithdrawalImpact;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 전 안내(06 KEEP-4e, #461). 탈퇴처럼 회원·호실을 함께 보므로 {@code auth}에 두고 {@code member}·{@code room}의 읽기
 * 창구만 부른다(09 3장). 읽기만 하고 잠그지 않으며 행동을 남기지 않는다. 호실을 나누는 기준은 {@code WithdrawalFate} 한 곳이다.
 */
@Service
@RequiredArgsConstructor
public class WithdrawPreviewService {

  private final MemberQueryService members;
  private final RoomQueryService rooms;

  /**
   * @throws BusinessException {@code LOGIN_REQUIRED}(탈퇴했거나 없는 회원의 남은 토큰)
   */
  @Transactional(readOnly = true)
  public WithdrawPreview preview(UUID memberId) {
    if (!members.isActive(memberId)) {
      throw new BusinessException(ErrorCode.LOGIN_REQUIRED);
    }
    WithdrawalImpact impact = rooms.withdrawalImpact(memberId);
    return new WithdrawPreview(
        impact.sharedRoomIds().size(),
        impact.counterparts(),
        impact.soloRooms(),
        impact.deletedOnBothWithdrawn());
  }
}
