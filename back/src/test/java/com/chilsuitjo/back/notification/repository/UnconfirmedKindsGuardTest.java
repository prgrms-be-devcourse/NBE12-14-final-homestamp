package com.chilsuitjo.back.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 미확인을 켤 종류(#370 K-11 1차 + 거주 종료 요청 A-10): 점검 확인처럼 도메인 후속이 아직 없는 종류는 켜지 못한다. */
class UnconfirmedKindsGuardTest {

  private static UnconfirmedStateStore store(List<RequestKind> kinds) {
    return new UnconfirmedStateStore(null, null, null, null, null, null, null, kinds);
  }

  @Test
  void 하자_확인_종료_확인_거주_종료_요청을_켤_수_있다() {
    assertThat(store(List.of(RequestKind.DEFECT_CONFIRM, RequestKind.CLOSE_CONFIRM)).enabledKinds())
        .containsExactlyInAnyOrder(RequestKind.DEFECT_CONFIRM, RequestKind.CLOSE_CONFIRM);
    assertThat(store(List.of(RequestKind.END_REQUEST)).enabledKinds())
        .containsExactly(RequestKind.END_REQUEST);
    assertThat(store(List.of()).enabledKinds()).isEmpty();
  }

  @Test
  void 점검_확인을_켜면_기동하지_않는다() {
    assertThatThrownBy(() -> store(List.of(RequestKind.INSPECTION_CONFIRM)))
        .isInstanceOf(IllegalStateException.class);
  }
}
