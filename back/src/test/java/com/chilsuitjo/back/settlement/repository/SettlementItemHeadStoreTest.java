package com.chilsuitjo.back.settlement.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.settlement.rule.SettlementItemStatus;
import org.junit.jupiter.api.Test;

/** 정산 항목 head의 상태 변환(돈 안건 장치 {@code AgendaStatus} → 항목 {@code SettlementItemStatus}). */
class SettlementItemHeadStoreTest {

  @Test
  void 합의_대기는_확인_대기로_쓴다() {
    assertThat(SettlementItemHeadStore.toItemStatus(AgendaStatus.PENDING))
        .isEqualTo(SettlementItemStatus.PENDING);
  }

  @Test
  void 합의_이견_제외는_그대로다() {
    assertThat(SettlementItemHeadStore.toItemStatus(AgendaStatus.AGREED))
        .isEqualTo(SettlementItemStatus.AGREED);
    assertThat(SettlementItemHeadStore.toItemStatus(AgendaStatus.DISPUTE))
        .isEqualTo(SettlementItemStatus.DISPUTE);
    assertThat(SettlementItemHeadStore.toItemStatus(AgendaStatus.EXCLUDED))
        .isEqualTo(SettlementItemStatus.EXCLUDED);
  }

  @Test
  void 정산_항목에는_미정과_비용_없음이_없다() {
    // 미정은 합의 없는 안을 거둘 때만 생기는데, 정산 항목은 ProposalTransitions가 막는다(decisions 2026-11-30)
    assertThatThrownBy(() -> SettlementItemHeadStore.toItemStatus(AgendaStatus.NONE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> SettlementItemHeadStore.toItemStatus(AgendaStatus.NO_COST))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
