package com.chilsuitjo.back.settlement.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.settlement.rule.DepositStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 보증금 head의 상태 변환(돈 안건 장치 {@code AgendaStatus} ↔ 정산 {@code DepositStatus}). */
class DepositAgendaHeadStoreTest {

  @ParameterizedTest
  @EnumSource(DepositStatus.class)
  void 보증금_상태는_돈_안건_상태로_갔다가_그대로_돌아온다(DepositStatus status) {
    assertThat(
            DepositAgendaHeadStore.toDepositStatus(DepositAgendaHeadStore.toAgendaStatus(status)))
        .isEqualTo(status);
  }

  @Test
  void 적기_전은_제안이_없는_NONE이다() {
    assertThat(DepositAgendaHeadStore.toAgendaStatus(DepositStatus.NOT_ENTERED))
        .isEqualTo(AgendaStatus.NONE);
  }

  @ParameterizedTest
  @EnumSource(
      value = AgendaStatus.class,
      names = {"NO_COST", "EXCLUDED"})
  void 보증금에는_비용_없음과_빼기가_없다(AgendaStatus status) {
    assertThatThrownBy(() -> DepositAgendaHeadStore.toDepositStatus(status))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
