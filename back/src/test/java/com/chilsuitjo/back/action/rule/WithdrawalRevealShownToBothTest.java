package com.chilsuitjo.back.action.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.room.rule.WithdrawalReveal;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

/**
 * "이제 보여요"가 세는 행동({@code WithdrawalReveal.COUNTED})에 원래 양쪽에 보이던 행동({@link
 * ActionVisibility#SHOWN_TO_BOTH})과 사진 지우기가 들어가지 않는지(#314 7313832422 1번). {@code SHOWN_TO_BOTH}가 이
 * 패키지 안에만 열려 있어 여기서 본다. 양쪽에 보이는 행동을 더하면 이 시험이 알린다.
 */
class WithdrawalRevealShownToBothTest {

  @Test
  void 양쪽에_보이던_행동과_사진_지우기는_세지_않는다() {
    assertThat(WithdrawalReveal.COUNTED)
        .doesNotContainAnyElementsOf(ActionVisibility.SHOWN_TO_BOTH);
    assertThat(WithdrawalReveal.COUNTED).doesNotContain(ActionType.ERASE_PHOTO);
  }

  @Test
  void 남긴_측에게만_보이는_행동은_세지_않는다() {
    // 나만 보는 행동은 탈퇴로 상대에게 새로 보이지 않는다(#822 B 리뷰)
    assertThat(WithdrawalReveal.COUNTED).doesNotContainAnyElementsOf(ActionVisibility.ONLY_ACTOR);
  }

  @Test
  void 세는_목록과_세지_않는_목록의_합은_모든_행동이다() {
    EnumSet<ActionType> all = EnumSet.noneOf(ActionType.class);
    all.addAll(WithdrawalReveal.COUNTED);
    all.addAll(WithdrawalReveal.NOT_COUNTED);
    assertThat(all).containsExactlyInAnyOrder(ActionType.values());
    assertThat(WithdrawalReveal.COUNTED).doesNotContainAnyElementsOf(WithdrawalReveal.NOT_COUNTED);
  }
}
