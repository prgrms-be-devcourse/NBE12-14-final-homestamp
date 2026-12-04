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
 * 탈퇴하면 지워지는 "공유를 그만둔 동안 남긴 기록"(03 6-4, 06 KEEP-4e·4g·4i·4j, #314 7311473259·7313832422
 * 2번·7315331443). 탈퇴 전 안내의 {@code unseenRecords}와 #775 부분 삭제 ②의 대상 고르기가 이 규칙 하나를 쓴다. 그래서 안내에서
 * "지워져요"라고 센 것과 실제로 지우는 것이 어긋나지 않는다. 행동 기록만으로 판단하고 읽기만 한다. 단위는 행동 하나다(다시 공유 미리보기 {@code
 * recordCount}와 단위가 같고, 남기는 행동을 빼므로 수는 그보다 적을 수 있다).
 *
 * <p><b>후보</b>: 탈퇴자 측({@code actorSide})이 지금 {@code sharing_stopped_at}보다 <b>엄격하게 뒤</b>에 남긴 {@link
 * ResumePreview#COUNTED} 행동(새 하자·진행 상황·사진 추가). 다시 공유했다가 또 그만뒀으면 지금 중단 뒤만이다(KEEP-4i).
 *
 * <p><b>①이 맡는 수리 건</b>: 그만둔 뒤 탈퇴자가 {@code REGISTER}한 건과, 부르는 쪽이 넘긴 ① 대상 머리({@code draftCaseIds},
 * #775 {@code WithdrawalDrafts}: 보인 적 없는 탈퇴자 측 수리 건)다. 이 건에 대고 남긴 후보는 ②가 건드리지 않는다({@link
 * #partialItems}에 넣지 않음). ①(V37 {@code purge_withdrawal_draft})이 건 전체를 지우거나 건 전체를 남긴다. 그래서 ①이
 * {@code KEPT_REFERENCED}로 남긴 건의 일부를 ②가 지우는 일이 없다(보존을 약하게 하지 않음).
 *
 * <ul>
 *   <li>그 건이 지워질 것으로 세는 것은 행동 기록에 보이는 ①의 남김 조건이 하나도 없을 때뿐이다: 그 건에 대고 남긴 행동(측 상관없이)에 붙은 사진 가운데 지운
 *       사진(누가 지웠든)이 있거나, 그 건에 탈퇴자 측이 아닌 행동(상대 측과 측이 없는 서버·운영 행동, V37 {@code actor_side IS DISTINCT
 *       FROM author}와 같음)이 있으면 남긴다({@link #keptCases})
 *   <li>①의 나머지 남김 조건(요청·링크·고친 내용·알림·보충·정산 항목·재발)은 행동 기록에 없어 여기서 볼 수 없다. 그만둔 뒤 만든 건에는 생기지 않는다: 그만둔
 *       사람은 {@code WHILE_SHARING_STOPPED} 행동만 남기고 상대는 그 건을 보지 못해 응답·요청이 생기지 않는다(B 7330965415 2번, C
 *       7313832422 2번 지불). <b>남은 한계</b>: 그만두기 전에 만든 보인 적 없는 건({@code draftCaseIds})은 이 확인 밖이라, 그런
 *       조건으로 ①이 남기면 안내 수가 실제 삭제보다 많을 수 있다. 반대로 그 건을 ①이 지우면 그만두기 전에 남긴 행동도 함께 지워지지만 "공유를 그만둔 동안 남긴
 *       기록"이 아니라 안내 수에는 넣지 않는다(안내 문구의 범위)
 * </ul>
 *
 * <p><b>②가 맡는 것</b>({@link #partialItems}): ①이 맡지 않는 수리 건(전에 보인 건)에 남긴 {@code NOTE_PROGRESS}·{@code
 * ADD_PHOTO}. 행동 하나가 한 단위이고, 그 행동의 payload {@code photos} 가운데 하나라도 지운 사진이면 행동과 사진 전체를 남긴다({@link
 * #keptItems}, KEEP-4j). 사진 하나씩 나눠 지우지 않는다.
 *
 * <p><b>거주 확인</b>({@code CONFIRM_LIVING}): 탈퇴자 측이 지금 중단 뒤에 남긴 것은 ②가 행동만 지운다(03 6-4 "나만 보는 기록 전부",
 * #775 B 7330965917 1번: 상태 행에 남는 값이 없음). 화면의 "기록"이 아니라 {@link #records}에는 넣지 않고 {@link
 * #livingConfirmations}로 따로 준다.
 */
public final class WithdrawalUnseen {

  private final List<ActionEntry> draftCaseActions;
  private final List<ActionEntry> partialItems;
  private final Set<UUID> keptCases;
  private final List<ActionEntry> keptItems;
  private final List<ActionEntry> livingConfirmations;

  private WithdrawalUnseen(
      List<ActionEntry> draftCaseActions,
      List<ActionEntry> partialItems,
      Set<UUID> keptCases,
      List<ActionEntry> keptItems,
      List<ActionEntry> livingConfirmations) {
    this.draftCaseActions = List.copyOf(draftCaseActions);
    this.partialItems = List.copyOf(partialItems);
    this.keptCases = Set.copyOf(keptCases);
    this.keptItems = List.copyOf(keptItems);
    this.livingConfirmations = List.copyOf(livingConfirmations);
  }

  /** ① 대상 머리를 모를 때(그만둔 뒤 만든 건만 ①로 본다). */
  public static WithdrawalUnseen of(
      List<ActionEntry> roomActions, PartySide withdrawerSide, Instant withdrawerStoppedAt) {
    return of(roomActions, withdrawerSide, withdrawerStoppedAt, Set.of());
  }

  /**
   * @param roomActions 이 호실의 행동 전체({@code ActionReader.findByRoom}). 지운 사진은 지운 때와 상관없이 보므로 거르기 전
   *     전체를 넘긴다
   * @param withdrawerSide 탈퇴하는 측
   * @param withdrawerStoppedAt 탈퇴자의 지금 공유 중단 시각. 공유 중이면 null(그러면 비어 있음)
   * @param draftCaseIds #775 ① 대상 수리 건 머리({@code WithdrawalDrafts}가 고른 {@code REPAIR_CASE}). 없으면 빈
   *     집합
   */
  public static WithdrawalUnseen of(
      List<ActionEntry> roomActions,
      PartySide withdrawerSide,
      Instant withdrawerStoppedAt,
      Set<UUID> draftCaseIds) {
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    Objects.requireNonNull(draftCaseIds, "draftCaseIds");
    if (withdrawerStoppedAt == null) {
      return new WithdrawalUnseen(List.of(), List.of(), Set.of(), List.of(), List.of());
    }
    Set<UUID> erased = ActionPhotos.erased(roomActions).keySet();
    List<ActionEntry> candidates =
        roomActions.stream()
            .filter(entry -> entry.actorSide() == withdrawerSide)
            .filter(entry -> entry.createdAt().isAfter(withdrawerStoppedAt))
            .filter(entry -> ResumePreview.COUNTED.contains(entry.type()))
            .toList();
    Set<UUID> firstCases = new HashSet<>(draftCaseIds);
    for (ActionEntry entry : candidates) {
      if (entry.type() == ActionType.REGISTER && caseOf(entry) != null) {
        firstCases.add(caseOf(entry));
      }
    }
    // ①이 맡는 건: 행동 기록에 보이는 남김 조건(지운 사진, 탈퇴자 측이 아닌 행동. 측 없는 행동 포함)이 있으면 건 전체를 남긴다
    Set<UUID> kept = new HashSet<>();
    for (ActionEntry entry : roomActions) {
      UUID caseId = caseOf(entry);
      if (caseId != null
          && firstCases.contains(caseId)
          && (hasErased(entry, erased) || entry.actorSide() != withdrawerSide)) {
        kept.add(caseId);
      }
    }
    List<ActionEntry> inFirst = new ArrayList<>();
    List<ActionEntry> partial = new ArrayList<>();
    List<ActionEntry> keptPartial = new ArrayList<>();
    for (ActionEntry entry : candidates) {
      UUID caseId = caseOf(entry);
      if (caseId != null && firstCases.contains(caseId)) {
        if (!kept.contains(caseId)) {
          inFirst.add(entry);
        }
      } else if (entry.type() != ActionType.REGISTER) {
        if (hasErased(entry, erased)) {
          keptPartial.add(entry);
        } else {
          partial.add(entry);
        }
      }
    }
    List<ActionEntry> living =
        roomActions.stream()
            .filter(entry -> entry.type() == ActionType.CONFIRM_LIVING)
            .filter(entry -> entry.actorSide() == withdrawerSide)
            .filter(entry -> entry.createdAt().isAfter(withdrawerStoppedAt))
            .toList();
    return new WithdrawalUnseen(inFirst, partial, kept, keptPartial, living);
  }

  /**
   * 지워지는 기록 수(06 KEEP-4e {@code unseenRecords}): {@link #draftCaseActions} + {@link #partialItems}.
   */
  public int records() {
    return draftCaseActions.size() + partialItems.size();
  }

  /**
   * #775 ②가 지울 행동: ①이 맡지 않는 수리 건에 그만둔 뒤 남긴 {@code NOTE_PROGRESS}·{@code ADD_PHOTO} 가운데 지운 사진이 붙지 않은
   * 것. {@code NOTE_PROGRESS}는 행동·진행 상황 행·그 행의 사진을, {@code ADD_PHOTO}는 행동·payload의 사진을 지운다. 삭제 기록은
   * 행동마다 ACTION, 사진마다 PHOTO와 {@code S3_DELETE}.
   */
  public List<ActionEntry> partialItems() {
    return partialItems;
  }

  /**
   * #775 ②가 행동만 지울 거주 확인({@code CONFIRM_LIVING}): 탈퇴자 측이 지금 중단 뒤에 남긴 것. 딸린 행·사진이 없고 남김 조건도 없다. 안내
   * 수({@link #records})에는 들지 않는다.
   */
  public List<ActionEntry> livingConfirmations() {
    return livingConfirmations;
  }

  /** ②가 남길 행동(지운 사진이 하나라도 붙음). #775가 남긴 수를 맞춰 볼 때 쓴다. */
  public List<ActionEntry> keptItems() {
    return keptItems;
  }

  /** ①이 지울 것으로 센 수리 건의 후보 행동(그만둔 뒤 남긴 것만). */
  public List<ActionEntry> draftCaseActions() {
    return draftCaseActions;
  }

  /**
   * ①이 맡는 건 가운데 행동 기록으로 이미 남김이 정해진 건(지운 사진·탈퇴자 측이 아닌 행동). ①의 {@code KEPT_REFERENCED}와 맞춰 볼 때 쓴다. 이
   * 밖의 건을 ①이 남기면 안내 수와 어긋나므로 #775가 알려야 한다.
   */
  public Set<UUID> keptCases() {
    return keptCases;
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
