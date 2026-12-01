package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.PhotoDigest;
import com.chilsuitjo.back.action.rule.ActionPhotos;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 탈퇴하면 지워지는 "공유를 그만둔 동안 남긴 기록"(03 6-4, 06 KEEP-4e·4g·4i·4j, #314 7311473259·7313832422 2번). 탈퇴 전
 * 안내의 {@code unseenRecords}와 #775 부분 삭제 ②(진행 상황·사진)의 대상 고르기가 이 규칙 하나를 쓴다. 그래서 안내에서 "지워져요"라고 센 것과
 * 실제로 지우는 것이 어긋나지 않는다.
 *
 * <p>후보: 탈퇴자 측이 지금 {@code sharing_stopped_at} <b>뒤</b>에 남긴 {@link ResumePreview#COUNTED} 행동(새 하자·진행
 * 상황·사진 추가). 다시 공유했다가 또 그만뒀으면 지금 중단 뒤만이다(KEEP-4i). 그만둔 사람이 남길 수 있는 다른 행동은 기록을 더하지 않아 세지 않는다({@link
 * ResumePreview#NOT_COUNTED}; 거주 확인은 ②가 지우지만 화면의 "기록"이 아니다).
 *
 * <p>후보를 두 묶음으로 나눈다.
 *
 * <ul>
 *   <li><b>그만둔 뒤 새로 만든 수리 건</b>({@code REGISTER}의 대상): 그 건에 대고 남긴 후보는 모두 그 건 하나의 묶음이다. 이 건은 #775
 *       ①(보인 적 없는 머리, V37 {@code purge_withdrawal_draft})이 통째로 지운다
 *   <li><b>그 밖</b>(전에 보인 수리 건에 남긴 진행 상황·사진 추가): 행동 하나가 한 묶음이다. #775 ②가 지운다({@link #partialItems})
 * </ul>
 *
 * <p>묶음에 붙은 사진 가운데 <b>지운 사진</b>(누가 지웠든, {@code ERASE_PHOTO})이 하나라도 있으면 그 묶음은 남긴다. ①이 {@code
 * KEPT_REFERENCED}로 남기는 조건과 같고(지운 사진 행동은 불변식 16으로 지우지 않음), ②도 KEEP-4j "애매하면 남긴다"를 같은 조건으로 쓴다. 운영
 * 명령의 지우기(#691 PHO-7)도 같은 행동이라 함께 걸린다. ①의 다른 남김 조건(상대 측 행·요청·링크·고친 내용·알림)은 그만둔 동안 만든 건에는 생기지
 * 않는다(상대가 볼 수 없고 그만둔 사람은 요청·고치기를 못 함, #314 7313832422 2번).
 *
 * <p>행동 기록만으로 판단하고 읽기만 한다. 단위는 행동 수다(다시 공유 미리보기 {@code recordCount}와 같음).
 */
public final class WithdrawalUnseen {

  private final List<ActionEntry> newCaseActions;
  private final List<ActionEntry> partialItems;

  private WithdrawalUnseen(List<ActionEntry> newCaseActions, List<ActionEntry> partialItems) {
    this.newCaseActions = List.copyOf(newCaseActions);
    this.partialItems = List.copyOf(partialItems);
  }

  /**
   * @param roomActions 이 호실의 행동 전체({@code ActionReader.findByRoom}). 지운 사진은 지운 때와 상관없이 보므로 거르기 전
   *     전체를 넘긴다
   * @param withdrawerSide 탈퇴하는 측
   * @param withdrawerStoppedAt 탈퇴자의 지금 공유 중단 시각. 공유 중이면 null(그러면 비어 있음)
   */
  public static WithdrawalUnseen of(
      List<ActionEntry> roomActions, PartySide withdrawerSide, Instant withdrawerStoppedAt) {
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    if (withdrawerStoppedAt == null) {
      return new WithdrawalUnseen(List.of(), List.of());
    }
    Set<UUID> erased = ActionPhotos.erased(roomActions).keySet();
    List<ActionEntry> candidates =
        roomActions.stream()
            .filter(entry -> entry.actorSide() == withdrawerSide)
            .filter(entry -> entry.createdAt().isAfter(withdrawerStoppedAt))
            .filter(entry -> ResumePreview.COUNTED.contains(entry.type()))
            .toList();
    Set<UUID> newCases = new HashSet<>();
    for (ActionEntry entry : candidates) {
      if (entry.type() == ActionType.REGISTER && caseOf(entry) != null) {
        newCases.add(caseOf(entry));
      }
    }
    // 새 수리 건 묶음은 그 건에 붙은 사진 가운데 지운 것이 있으면 통째로 남긴다(①과 같은 판단)
    Set<UUID> keptCases = new HashSet<>();
    for (ActionEntry entry : roomActions) {
      UUID caseId = caseOf(entry);
      if (caseId != null && newCases.contains(caseId) && hasErased(entry, erased)) {
        keptCases.add(caseId);
      }
    }
    List<ActionEntry> inNewCases = new ArrayList<>();
    List<ActionEntry> partial = new ArrayList<>();
    for (ActionEntry entry : candidates) {
      UUID caseId = caseOf(entry);
      if (caseId != null && newCases.contains(caseId)) {
        if (!keptCases.contains(caseId)) {
          inNewCases.add(entry);
        }
      } else if (!hasErased(entry, erased)) {
        partial.add(entry);
      }
    }
    return new WithdrawalUnseen(inNewCases, partial);
  }

  /** 지워지는 기록 수(06 KEEP-4e {@code unseenRecords}). */
  public int records() {
    return newCaseActions.size() + partialItems.size();
  }

  /**
   * #775 ②가 지울 행동: 전에 보인 수리 건에 그만둔 뒤 남긴 진행 상황({@code NOTE_PROGRESS})과 사진 추가({@code ADD_PHOTO}), 지운
   * 사진이 붙은 것은 뺌. 행동에 딸린 진행 상황 행·사진 행은 ②가 이 행동에서 찾는다.
   */
  public List<ActionEntry> partialItems() {
    return partialItems;
  }

  /** 그만둔 뒤 새로 만든 수리 건 가운데 #775 ①이 통째로 지울 건의 행동(지운 사진이 붙은 건은 뺌). */
  public List<ActionEntry> newCaseActions() {
    return newCaseActions;
  }

  private static UUID caseOf(ActionEntry entry) {
    return entry.target() != null && entry.target().kind() == TargetKind.REPAIR_CASE
        ? entry.target().id()
        : null;
  }

  private static boolean hasErased(ActionEntry entry, Set<UUID> erased) {
    for (PhotoDigest photo : ActionPhotos.attached(entry)) {
      if (erased.contains(photo.photoId())) {
        return true;
      }
    }
    return false;
  }
}
