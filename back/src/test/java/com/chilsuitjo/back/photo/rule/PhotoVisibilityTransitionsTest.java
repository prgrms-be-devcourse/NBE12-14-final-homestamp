package com.chilsuitjo.back.photo.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.photo.rule.PhotoVisibilityTransitions.State;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PhotoVisibilityTransitionsTest {

  private static final UUID ROOM = UUID.randomUUID();
  private static final Instant RELEASED = Instant.parse("2026-11-30T00:00:00Z");
  private static final PhotoPresentation HIDDEN_AND_WRONG =
      new PhotoPresentation(true, RELEASED.plusSeconds(10));

  private final PhotoVisibilityTransitions rules = new PhotoVisibilityTransitions();

  @Test
  void PHO_5b_지우면_지운_상태가_되고_표시는_그대로다() {
    State next =
        rules.apply(tenantPhoto(null, false), action(ActionType.ERASE_PHOTO, PartySide.TENANT));

    assertThat(next.erased()).isTrue();
    assertThat(next.presentation()).isEqualTo(HIDDEN_AND_WRONG);
    assertThat(next.uploadedBy()).isEqualTo(PartySide.TENANT);
  }

  @Test
  void PHO_5a_남이_올린_사진은_NOT_UPLOADER() {
    assertRejected(
        tenantPhoto(null, false),
        action(ActionType.ERASE_PHOTO, PartySide.LANDLORD),
        ErrorCode.NOT_UPLOADER);
  }

  @Test
  void 불변식_16_지운_사진은_다시_지우거나_표시를_바꿀_수_없다() {
    assertRejected(
        tenantPhoto(null, true),
        action(ActionType.ERASE_PHOTO, PartySide.TENANT),
        ErrorCode.ALREADY_ERASED);
    assertRejected(
        tenantPhoto(null, true),
        action(ActionType.SHOW_PHOTO, PartySide.TENANT),
        ErrorCode.ALREADY_ERASED);
  }

  @Test
  void 공유를_그만둔_뒤에도_내_사진은_지운다() {
    State stopped = tenantPhoto(RELEASED.plusSeconds(60), false);

    assertThat(rules.apply(stopped, action(ActionType.ERASE_PHOTO, PartySide.TENANT)).erased())
        .isTrue();
  }

  @Test
  void 열린_호실의_내_사진에는_지우기_버튼이_붙는다() {
    assertThat(rules.available(PartySide.TENANT, false, PhotoPresentation.INITIAL, open()))
        .containsExactly("hide-on-link", "mark-wrong", "erase");
    assertThat(rules.available(PartySide.TENANT, false, HIDDEN_AND_WRONG, open()))
        .containsExactly("show-on-link", "unmark-wrong", "erase");
  }

  @Test
  void PHO_5c_정산_완료와_합류_전_기록과_공유_중단에서는_지우기만_남는다() {
    var settled = new RoomGate(ROOM, PartySide.TENANT, true, false, false, true);
    var joined = new RoomGate(ROOM, PartySide.TENANT, false, true, false, false);
    var stopped = new RoomGate(ROOM, PartySide.TENANT, false, false, true, false);

    for (RoomGate gate : List.of(settled, joined, stopped)) {
      assertThat(rules.available(PartySide.TENANT, false, PhotoPresentation.INITIAL, gate))
          .containsExactly("erase");
    }
  }

  @Test
  void 지운_사진과_남의_사진에는_버튼이_없다() {
    assertThat(rules.available(PartySide.TENANT, true, PhotoPresentation.INITIAL, open()))
        .isEmpty();
    assertThat(rules.available(PartySide.LANDLORD, false, PhotoPresentation.INITIAL, open()))
        .isEmpty();
  }

  private static State tenantPhoto(Instant counterpartCutoff, boolean erased) {
    return new State(PartySide.TENANT, RELEASED, counterpartCutoff, erased, HIDDEN_AND_WRONG);
  }

  private static RoomGate open() {
    return RoomGate.open(ROOM, PartySide.TENANT);
  }

  private static ActionEntry action(ActionType type, PartySide side) {
    return new ActionEntry(
        UUID.randomUUID(),
        ROOM,
        1,
        type,
        side,
        "member",
        "key",
        null,
        null,
        null,
        null,
        null,
        Map.of(),
        RELEASED.plusSeconds(120));
  }

  private void assertRejected(State now, ActionEntry action, ErrorCode code) {
    assertThatThrownBy(() -> rules.apply(now, action))
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.errorCode()).isEqualTo(code));
  }
}
