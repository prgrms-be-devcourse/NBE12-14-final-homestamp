package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.repair.repository.RepairCaseRepository;
import com.chilsuitjo.back.repair.rule.RepairSight;
import com.chilsuitjo.back.room.service.ShownOnWithdrawal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 때 수리 건의 공개 시각 채우기({@link ShownOnWithdrawal}, #561·#569·#580). 상대가 공유를 그만둔 동안 탈퇴하는 측이 등록한 수리 건은
 * 상대에게 보인 적이 없어 {@code first_shown_at}이 비어 있다. 그대로 두면 탈퇴 삭제 ①("보인 적 없는 머리는 초안으로 지움", 05 2-10)에
 * 걸리지만, (라)에서 그 건은 공동 기록이라 탈퇴로 남은 사람의 보기 고정이 풀리는 순간 실제로 보이게 된다(decisions 2026-11-30).
 *
 * <p>고르는 기준은 상세·목록과 같은 {@link RepairSight#sees}를 탈퇴 기준 시각 = {@code withdrawerStoppedAt}으로 본 값이다.
 * 탈퇴자 자신이 그만둔 뒤 등록한 건은 그 사람만 보는 기록이라 채우지 않아 ①로 지워진다. 상대가 그만둔 시각으로 아래를 자르지 않는다({@link
 * ShownOnWithdrawal} "애매하면 남긴다"). 수리 건은 등록하면 바로 보내지므로 초안 상태가 따로 없다.
 */
@Service
@RequiredArgsConstructor
public class RepairShownOnWithdrawal implements ShownOnWithdrawal {

  private final RepairCaseRepository cases;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markShownOnWithdrawal(
      UUID roomRecordId, PartySide withdrawerSide, Instant withdrawerStoppedAt, Instant at) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    Objects.requireNonNull(at, "at");
    RepairSight remaining =
        new RepairSight(remainingSide(withdrawerSide), null, withdrawerStoppedAt);
    cases
        .findByRoomRecordIdAndCreatedBySideAndFirstShownAtIsNull(roomRecordId, withdrawerSide)
        .stream()
        .filter(row -> remaining.sees(withdrawerSide, row.getCreatedAt()))
        .forEach(row -> row.markShown(at));
  }

  private static PartySide remainingSide(PartySide withdrawerSide) {
    return withdrawerSide == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
  }
}
