package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 탈퇴로 "이제 보이는" 기록이 있나(03 6-4, #370 Q11, #314 7308035785 2번). */
class WithdrawalRevealTest {

  private static final Instant REMAINING_STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  @Test
  void 남은_사람이_그만둔_뒤_탈퇴자가_남긴_기록이_있으면_참() {
    List<ActionEntry> actions = List.of(entry(ActionType.REGISTER, PartySide.TENANT, after(10)));

    assertThat(WithdrawalReveal.revealed(actions, PartySide.TENANT, null, REMAINING_STOPPED))
        .isTrue();
  }

  @Test
  void 남은_사람이_공유_중이면_거짓() {
    List<ActionEntry> actions = List.of(entry(ActionType.REGISTER, PartySide.TENANT, after(10)));

    assertThat(WithdrawalReveal.revealed(actions, PartySide.TENANT, null, null)).isFalse();
  }

  @Test
  void 그만두기_전_기록과_남은_사람의_기록과_기록이_아닌_행동은_세지_않는다() {
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.REGISTER, PartySide.TENANT, REMAINING_STOPPED.minusSeconds(1)),
            entry(ActionType.REGISTER, PartySide.TENANT, REMAINING_STOPPED),
            entry(ActionType.REGISTER, PartySide.LANDLORD, after(1)),
            entry(ActionType.ADD_PART, PartySide.TENANT, after(2)),
            entry(ActionType.LINK_VIEW, PartySide.TENANT, after(3)),
            entry(ActionType.MOVE_OUT, PartySide.TENANT, after(4)),
            entry(ActionType.HIDE_PHOTO, PartySide.TENANT, after(5)),
            entry(ActionType.STOP_SHARING, PartySide.TENANT, after(6)));

    assertThat(WithdrawalReveal.revealed(actions, PartySide.TENANT, null, REMAINING_STOPPED))
        .isFalse();
  }

  @Test
  void 거주_종료_요청과_정산_끝내기_사진_지우기만_남겼으면_거짓이고_세지_않는다() {
    // 원래 양쪽에 보이던 행동은 "이제 보이는" 기록이 아니다(#314 7313832422 1번)
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.REQUEST_END, PartySide.TENANT, after(1)),
            entry(ActionType.MOVE_OUT, PartySide.TENANT, after(2)),
            entry(ActionType.CONFIRM_FINISH, PartySide.TENANT, after(3)),
            entry(ActionType.FINISH_ALONE, PartySide.TENANT, after(4)),
            entry(ActionType.ERASE_PHOTO, PartySide.TENANT, after(5)));

    assertThat(WithdrawalReveal.revealed(actions, PartySide.TENANT, null, REMAINING_STOPPED))
        .isFalse();
    assertThat(WithdrawalReveal.count(actions, PartySide.TENANT, null, REMAINING_STOPPED)).isZero();
  }

  @Test
  void 센_행동_수를_돌려준다() {
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.REGISTER, PartySide.TENANT, after(1)),
            entry(ActionType.RECORD_PAYMENT, PartySide.TENANT, after(2)),
            entry(ActionType.REQUEST_END, PartySide.TENANT, after(3)),
            entry(ActionType.NOTE_PROGRESS, PartySide.LANDLORD, after(4)));

    assertThat(WithdrawalReveal.count(actions, PartySide.TENANT, null, REMAINING_STOPPED))
        .isEqualTo(2);
  }

  @Test
  void 돈_고친_내용_점검_기록도_센다() {
    for (ActionType type :
        List.of(ActionType.RECORD_PAYMENT, ActionType.CORRECT, ActionType.ADD_ITEM)) {
      assertThat(
              WithdrawalReveal.revealed(
                  List.of(entry(type, PartySide.TENANT, after(1))),
                  PartySide.TENANT,
                  null,
                  REMAINING_STOPPED))
          .as(type.name())
          .isTrue();
    }
  }

  @Test
  void 탈퇴자도_그만뒀으면_그_시각까지만_센다() {
    Instant withdrawerStopped = after(5);
    List<ActionEntry> later = List.of(entry(ActionType.REGISTER, PartySide.TENANT, after(6)));
    List<ActionEntry> atStop =
        List.of(entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, withdrawerStopped));

    assertThat(
            WithdrawalReveal.revealed(
                later, PartySide.TENANT, withdrawerStopped, REMAINING_STOPPED))
        .isFalse();
    assertThat(
            WithdrawalReveal.revealed(
                atStop, PartySide.TENANT, withdrawerStopped, REMAINING_STOPPED))
        .isTrue();
  }

  @Test
  void 탈퇴자가_먼저_그만뒀으면_거짓() {
    List<ActionEntry> actions = List.of(entry(ActionType.REGISTER, PartySide.TENANT, after(10)));

    assertThat(
            WithdrawalReveal.revealed(
                actions, PartySide.TENANT, REMAINING_STOPPED.minusSeconds(60), REMAINING_STOPPED))
        .isFalse();
  }

  private static Instant after(long seconds) {
    return REMAINING_STOPPED.plusSeconds(seconds);
  }

  private static ActionEntry entry(ActionType type, PartySide side, Instant at) {
    return new ActionEntry(
        UUID.randomUUID(),
        null,
        0,
        type,
        side,
        "member",
        "k-" + UUID.randomUUID(),
        null,
        null,
        null,
        null,
        null,
        Map.of(),
        at);
  }
}
