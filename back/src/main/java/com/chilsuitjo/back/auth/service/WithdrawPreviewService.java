package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.dto.WithdrawPreview;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.member.service.MemberQueryService;
import com.chilsuitjo.back.repair.service.RepairListService;
import com.chilsuitjo.back.room.dto.WithdrawalImpact;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 전 안내(06 KEEP-4e, #461). 탈퇴처럼 회원·호실을 함께 보므로 {@code auth}에 두고 {@code member}·{@code room}·{@code
 * repair}의 읽기 창구만 부른다(09 3장). 읽기만 하고 잠그지 않으며 행동을 남기지 않는다. 호실을 나누는 기준은 {@code WithdrawalFate} 한 곳이다.
 *
 * <p>진행 중인 수리 건은 room이 거른 보존되는 미정산 공동 기록 호실({@link WithdrawalImpact#unsettledSharedRoomIds})만
 * repair에 넘겨 센다. 정산 완료·상대 탈퇴 호실을 거르는 것은 room 판단이고, 보이는 범위·상태는 repair가 목록과 같게 센다(#461 B 답).
 *
 * <p>잠그지 않으므로 room을 읽은 뒤 같은 회원의 탈퇴가 먼저 커밋되면 repair가 그 호실을 당사자가 아닌 호실로 보고 {@code NOT_FOUND}가 날 수 있다.
 * 탈퇴한 회원은 다음 요청부터 {@code LOGIN_REQUIRED}라 따로 막지 않는다.
 */
@Service
@RequiredArgsConstructor
public class WithdrawPreviewService {

  private final MemberQueryService members;
  private final RoomQueryService rooms;
  private final RepairListService repairs;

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
        impact.deletedOnBothWithdrawn(),
        openRepairs(impact, memberId),
        impact.unseenRecords(),
        impact.revealedRecords());
  }

  private int openRepairs(WithdrawalImpact impact, UUID memberId) {
    if (impact.unsettledSharedRoomIds().isEmpty()) {
      return 0;
    }
    return repairs.openCounts(impact.unsettledSharedRoomIds(), memberId).values().stream()
        .mapToInt(Integer::intValue)
        .sum();
  }
}
