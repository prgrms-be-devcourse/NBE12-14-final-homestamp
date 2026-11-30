package com.chilsuitjo.back.photo.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import java.time.Instant;

/** 회원 카드와 링크에 반영하는 두 사진 상태. 행동 기록에서도 같은 규칙으로 되살린다. */
public record PhotoPresentation(boolean hiddenOnLink, Instant markedWrongAt) {

  public static final PhotoPresentation INITIAL = new PhotoPresentation(false, null);

  public PhotoPresentation apply(ActionEntry action) {
    return switch (action.type()) {
      case HIDE_PHOTO -> new PhotoPresentation(true, markedWrongAt);
      case SHOW_PHOTO -> new PhotoPresentation(false, markedWrongAt);
      case MARK_PHOTO_WRONG -> new PhotoPresentation(hiddenOnLink, action.createdAt());
      case UNMARK_PHOTO_WRONG -> new PhotoPresentation(hiddenOnLink, null);
      default -> throw new IllegalArgumentException("사진의 공개나 표시를 바꾸는 행동이 아니에요");
    };
  }
}
