package com.chilsuitjo.back.photo.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** 사진 공개·표시를 바꾸거나 파일을 지울 때와 사진 카드의 버튼을 계산할 때 같은 규칙을 쓴다. */
@Component
public class PhotoVisibilityTransitions implements Transitions<PhotoVisibilityTransitions.State> {

  public record State(
      PartySide uploadedBy,
      Instant releasedAt,
      Instant counterpartCutoff,
      boolean erased,
      PhotoPresentation presentation) {}

  @Override
  public State initial() {
    return new State(null, null, null, false, PhotoPresentation.INITIAL);
  }

  @Override
  public State apply(State now, ActionEntry action) {
    ActionType type = action.type();
    if (now.uploadedBy() == null) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    if (byOperator(action)) {
      return eraseByOperator(now, type);
    }
    PartySide side = action.actorSide();
    if (!PhotoSight.visibleTo(now.uploadedBy(), now.releasedAt(), side, now.counterpartCutoff())) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    if (side != now.uploadedBy()) {
      throw new BusinessException(ErrorCode.NOT_UPLOADER);
    }
    if (now.erased()) {
      throw new BusinessException(ErrorCode.ALREADY_ERASED);
    }
    if (!changesState(now.presentation(), type)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (type == ActionType.ERASE_PHOTO) {
      // 지우기는 표시를 바꾸지 않는다. 숨김·잘못 올림 표시는 지운 때 모습으로 남는다
      return new State(
          now.uploadedBy(), now.releasedAt(), now.counterpartCutoff(), true, now.presentation());
    }
    return new State(
        now.uploadedBy(),
        now.releasedAt(),
        now.counterpartCutoff(),
        now.erased(),
        now.presentation().apply(action));
  }

  /**
   * 운영 명령({@code ops:<담당>})은 사진 속 다른 사람의 요청으로 파일을 지우는 것만 한다(06 PHO-7a, 불변식 16 예외). 측이 없어 보이는 범위·올린
   * 측 검사를 하지 않고, 지운 사진은 다시 지우지 않는다. 표시는 지운 때 모습으로 남는다.
   */
  private static State eraseByOperator(State now, ActionType type) {
    if (type != ActionType.ERASE_PHOTO) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (now.erased()) {
      throw new BusinessException(ErrorCode.ALREADY_ERASED);
    }
    return new State(
        now.uploadedBy(), now.releasedAt(), now.counterpartCutoff(), true, now.presentation());
  }

  /** 운영 명령으로 남은 행동인가({@code Actor.ops}의 {@code ops:<담당>}). */
  private static boolean byOperator(ActionEntry action) {
    return action.actorKey() != null && action.actorKey().startsWith("ops:");
  }

  public List<String> available(
      PartySide uploadedBy, boolean erased, PhotoPresentation presentation, RoomGate gate) {
    if (uploadedBy != gate.side() || erased) {
      return List.of();
    }
    return Stream.of(
            ActionType.HIDE_PHOTO,
            ActionType.SHOW_PHOTO,
            ActionType.MARK_PHOTO_WRONG,
            ActionType.UNMARK_PHOTO_WRONG,
            ActionType.ERASE_PHOTO)
        .filter(type -> gate.rejection(type).isEmpty() && changesState(presentation, type))
        .map(PhotoVisibilityTransitions::path)
        .toList();
  }

  private static boolean changesState(PhotoPresentation now, ActionType type) {
    return switch (type) {
      case HIDE_PHOTO -> !now.hiddenOnLink();
      case SHOW_PHOTO -> now.hiddenOnLink();
      case MARK_PHOTO_WRONG -> now.markedWrongAt() == null;
      case UNMARK_PHOTO_WRONG -> now.markedWrongAt() != null;
      // 지운 사진은 apply·available이 먼저 거른다
      case ERASE_PHOTO -> true;
      default -> false;
    };
  }

  private static String path(ActionType type) {
    return switch (type) {
      case HIDE_PHOTO -> "hide-on-link";
      case SHOW_PHOTO -> "show-on-link";
      case MARK_PHOTO_WRONG -> "mark-wrong";
      case UNMARK_PHOTO_WRONG -> "unmark-wrong";
      case ERASE_PHOTO -> "erase";
      default -> throw new IllegalArgumentException("사진 행동이 아니에요: " + type);
    };
  }
}
