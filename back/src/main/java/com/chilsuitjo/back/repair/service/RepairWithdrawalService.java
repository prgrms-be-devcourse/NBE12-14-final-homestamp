package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.repair.entity.RepairCase;
import com.chilsuitjo.back.repair.repository.RepairCaseRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴에서 수리 쪽 일(06 KEEP-4, #314·#561·#569). 다른 도메인(탈퇴 흐름)이 부르는 창구다.
 *
 * <p>아직 탈퇴 흐름에 연결되지 않았다. 지금 탈퇴는 공유를 그만둔 적 있는 호실이면 막혀 있어({@code RoomWithdrawalService.leave}의 임시 막음,
 * #314) 이 일이 생기지 않는다. 그 막음을 푸는 (라) 적용 PR에서 부른다.
 */
@Service
@RequiredArgsConstructor
public class RepairWithdrawalService {

  private final RepairCaseRepository cases;
  private final CounterpartReader parties;

  /**
   * 상대가 공유를 그만둔 동안 탈퇴자가 등록한 수리 건에 상대에게 보인 시각({@code first_shown_at})을 탈퇴 시각으로 채운다(#561 B·C·D 리뷰, 05
   * 2-10 "초안").
   *
   * <p>그 건은 상대가 그만둔 동안 만들어 상대에게 보인 적이 없어 {@code first_shown_at}이 비어 있다. 그대로 두면 탈퇴 삭제 ①("보인 적 없는 머리는
   * 초안으로 지움")에 걸리지만, (라)에서 그 건은 지우지 않는 공동 기록이고 탈퇴로 남은 사람의 보기 고정이 풀려 그때 실제로 보이게 된다. 그래서 "실제로 보이게 된
   * 시각에 채운다"는 규칙대로 탈퇴 시각을 남긴다.
   *
   * <p>채우는 건: 탈퇴자 측이 등록했고 {@code first_shown_at}이 비었으며, 상대의 공유 중단 시각 이후(같은 시각 포함)에 등록한 건. 탈퇴자 자신이
   * 공유를 그만둔 뒤에 등록한 건은 그 사람만 보는 기록이라 (라)대로 지우는 쪽이므로 채우지 않는다. 상대가 공유를 그만두지 않았거나 이미 탈퇴했으면 아무것도 하지
   * 않는다(상대 없을 때 남긴 초안은 그대로 초안).
   *
   * <p>자리의 공유 중단 시각은 탈퇴해도 지우지 않으므로({@code Party.withdraw}) 탈퇴 자리 상태를 바꾸기 전·후 어느 때 불러도 같다. 호실 기록 행을
   * 잠근 탈퇴 트랜잭션 안에서, 탈퇴 삭제보다 먼저 부른다.
   *
   * @param roomRecordId 탈퇴자의 호실
   * @param withdrawerSide 탈퇴자 측
   * @param at 탈퇴 시각(회원 {@code withdrawn_at}과 같은 값)
   * @return 채운 수리 건 수
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public int markShownOnWithdrawal(UUID roomRecordId, PartySide withdrawerSide, Instant at) {
    Objects.requireNonNull(at, "at");
    RoomParties room = parties.read(roomRecordId, withdrawerSide);
    Instant counterpartStopped = room.counterpart().sharingStoppedAt();
    if (counterpartStopped == null || room.counterpart().withdrawn()) {
      return 0;
    }
    Instant ownStopped = room.mine().sharingStoppedAt();
    List<RepairCase> shownNow =
        cases
            .findByRoomRecordIdAndCreatedBySideAndFirstShownAtIsNull(roomRecordId, withdrawerSide)
            .stream()
            .filter(row -> !row.getCreatedAt().isBefore(counterpartStopped))
            .filter(row -> ownStopped == null || !row.getCreatedAt().isAfter(ownStopped))
            .toList();
    shownNow.forEach(row -> row.markShown(at));
    return shownNow.size();
  }
}
