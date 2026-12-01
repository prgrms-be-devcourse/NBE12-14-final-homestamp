package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UnconfirmedTransitionsTest {

  @Test
  void 처음_상태는_정한_미확인_처리가_없다() {
    assertThat(UnconfirmedTransitions.INSTANCE.initial()).isNull();
  }

  @Test
  void 미확인_처리_행동은_잠근_뒤_정한_처리를_바꾸지_않고_그대로_넘긴다() {
    UnconfirmedPlan plan =
        new UnconfirmedPlan(
            UUID.randomUUID(),
            UUID.randomUUID(),
            Instant.parse("2026-11-28T00:00:00Z"),
            SoloReason.UNCONFIRMED,
            UUID.randomUUID());

    assertThat(UnconfirmedTransitions.INSTANCE.apply(plan, markUnconfirmed())).isSameAs(plan);
  }

  private static ActionEntry markUnconfirmed() {
    return new ActionEntry(
        null,
        null,
        0,
        ActionType.MARK_UNCONFIRMED,
        null,
        "server",
        "unconfirmed:r1:-",
        null,
        null,
        null,
        null,
        null,
        Map.of(),
        Instant.parse("2026-11-28T00:00:00Z"));
  }
}
