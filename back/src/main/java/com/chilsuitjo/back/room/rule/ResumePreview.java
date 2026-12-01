package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.PhotoDigest;
import com.chilsuitjo.back.action.rule.ActionPhotos;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 다시 공유 미리보기(03 B "다시 공유하기"·6-2 "다시 공유할 때", 06 CONS-3h): 그만둔 동안 내가 남겨 다시 공유하면 상대에게 보이게 될 기록의 수.
 *
 * <p>행동 기록만으로 센다(사진 지문은 행동 payload, 지운 사진은 {@code ERASE_PHOTO}, {@link ActionPhotos}). 그만둔 사람이 남길 수
 * 있는 행동은 {@code ActionType}의 {@code WHILE_SHARING_STOPPED} 허용 목록뿐이라(pipeline이 나머지를 막음), 그 가운데 새 기록을
 * 더하는 세 행동만 센다. 나머지 허용 행동은 세지 않는다: 거주 확인({@code CONFIRM_LIVING})은 나만 보는 행동이고, 이사·거주 종료 요청과 답은 공유
 * 중단과 상관없이 이미 양쪽에 보이며(불변식 18), 다시 공유·공유 동의·문자 그만 받기·사진 지우기는 기록을 더하지 않는다. 허용 목록이 바뀌면 이 분류도 함께
 * 본다({@link #COUNTED}·{@link #NOT_COUNTED}, 시험이 둘의 합이 허용 목록과 같은지 본다).
 *
 * <ul>
 *   <li>{@code newRepairCases}: 새 하자({@code REGISTER})
 *   <li>{@code progressNotes}: 진행 상황({@code NOTE_PROGRESS})
 *   <li>{@code photos}: 위 행동과 사진 추가({@code ADD_PHOTO})로 붙인 사진 가운데 지금 지워지지 않은 것(미리보기에서 지울 수 있다, 03
 *       B)
 *   <li>{@code recordCount}: 센 행동의 수. 행동은 지워지지 않아 늘기만 한다. 다시 공유 요청이 미리보기에서 본 값과 비교한다(CONS-3h). 사진을
 *       지우면 사진 수는 줄지만 이 값은 그대로라, 새 기록을 남기고 사진 하나를 지워 합이 같아져도 다시 보여 준다
 * </ul>
 *
 * <p>상대도 그만둔 상태면 상대가 그만둔 시각 뒤 기록은 상대가 다시 공유할 때 보이게 된다(03 B). 그때 다시 미리보기가 없으므로 그 기록도 지금 함께 센다.
 *
 * @param since 내가 그만둔 시각
 */
public record ResumePreview(
    Instant since, int newRepairCases, int progressNotes, int photos, int recordCount) {

  /** 세는 행동: 그만둔 동안 새 기록을 더한다. */
  public static final Set<ActionType> COUNTED =
      Set.of(ActionType.REGISTER, ActionType.NOTE_PROGRESS, ActionType.ADD_PHOTO);

  /** 그만둔 사람에게 허용되지만 세지 않는 행동(위 설명). */
  public static final Set<ActionType> NOT_COUNTED =
      Set.of(
          ActionType.SHARE_CONSENT,
          ActionType.RESUME_SHARING,
          ActionType.MOVE_OUT,
          ActionType.REQUEST_END,
          ActionType.CONFIRM_END,
          ActionType.REJECT_END,
          ActionType.CONFIRM_LIVING,
          ActionType.OPT_OUT,
          ActionType.ERASE_PHOTO);

  public ResumePreview {
    Objects.requireNonNull(since, "since");
  }

  /**
   * @param roomActions 이 호실의 행동 전체({@code ActionReader.findByRoom}, {@code room_seq} 순). 지운 사진은 지운
   *     때와 상관없이 빼므로 시각으로 거르기 전 전체를 넘긴다
   * @param mySide 다시 공유하려는 측
   * @param since 그 측이 그만둔 시각. 이 시각 <b>뒤</b>의 행동만 센다(그만두기 행동 자신이 이 시각이다)
   */
  public static ResumePreview count(
      List<ActionEntry> roomActions, PartySide mySide, Instant since) {
    Objects.requireNonNull(mySide, "mySide");
    Objects.requireNonNull(since, "since");
    Map<UUID, ActionPhotos.Erased> erased = ActionPhotos.erased(roomActions);
    int repairCases = 0;
    int notes = 0;
    int records = 0;
    Set<UUID> photos = new HashSet<>();
    for (ActionEntry entry : roomActions) {
      if (entry.actorSide() != mySide
          || !entry.createdAt().isAfter(since)
          || !COUNTED.contains(entry.type())) {
        continue;
      }
      records++;
      if (entry.type() == ActionType.REGISTER) {
        repairCases++;
      } else if (entry.type() == ActionType.NOTE_PROGRESS) {
        notes++;
      }
      for (PhotoDigest photo : ActionPhotos.attached(entry)) {
        if (!erased.containsKey(photo.photoId())) {
          photos.add(photo.photoId());
        }
      }
    }
    return new ResumePreview(since, repairCases, notes, photos.size(), records);
  }
}
