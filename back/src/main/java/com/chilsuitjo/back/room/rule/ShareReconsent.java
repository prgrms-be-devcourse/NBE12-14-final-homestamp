package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;

/**
 * 기록 공유 동의를 다시 받아야 하나(03 6-2 "문구가 바뀌면 그 호실 기록에서 다시 동의", 06 CONS-2c, decisions 2026-12-03).
 *
 * <p>그 호실에서 내가 남긴 <b>마지막</b> {@code SHARE_CONSENT}의 판이 지금 판이 아니고, 지금 공유하는 자리({@code CONNECTED})일 때만
 * 참이다. 정산 완료 호실도 기록이 공유되므로 묻는다. 빠지는 사람은 다른 길에서 지금 판으로 동의한다:
 *
 * <ul>
 *   <li>공유를 그만둔 사람({@code SHARING_STOPPED}): 다시 공유할 때 지금 판을 요구한다({@code resume-sharing})
 *   <li>초대만 받은 사람: 아직 자리가 없고, 연결할 때 지금 판으로 동의한다
 *   <li>동의 기록이 없는 사람(초대하지 않은 혼자 기록): 공유한 적이 없다
 *   <li>탈퇴한 사람: 호실에 들어올 수 없다
 * </ul>
 *
 * <p>옛 판 동의 기록은 고치지 않는다. 다시 동의하면 지금 판으로 {@code SHARE_CONSENT} 한 줄을 더한다(행동 기록은 덧붙이기만).
 */
public final class ShareReconsent {

  /** 호실 상세·공유 내역 {@code availableActions}의 이름({@code POST /api/rooms/{id}/share-consent}). */
  public static final String ACTION = "reconsent-sharing";

  private ShareReconsent() {}

  /**
   * @param myStatus 내 자리 상태
   * @param myConsents 그 호실에서 내가 남긴 행동(공유 동의가 아닌 행동은 무시한다)
   * @param currentVersion 지금 판(06 0-1 {@code terms.version.share-consent})
   */
  public static boolean needed(
      PartyStatus myStatus, Collection<ActionEntry> myConsents, String currentVersion) {
    Objects.requireNonNull(currentVersion, "currentVersion");
    if (myStatus != PartyStatus.CONNECTED || myConsents == null) {
      return false;
    }
    return myConsents.stream()
        .filter(entry -> entry.type() == ActionType.SHARE_CONSENT)
        .max(Comparator.comparingLong(ActionEntry::roomSeq))
        .map(last -> !currentVersion.equals(String.valueOf(last.payload().get("consentVersion"))))
        .orElse(false);
  }
}
