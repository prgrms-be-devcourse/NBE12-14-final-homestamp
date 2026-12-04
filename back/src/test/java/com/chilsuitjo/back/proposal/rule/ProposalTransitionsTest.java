package com.chilsuitjo.back.proposal.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 돈 안건 제안·동의·이견·철회 규칙(03 1-2·E, 06 MONEY-3). 순수 함수라 pipeline 없이 부른다(안내서 5-1).
 *
 * <p>기대값: 06 3장 MONEY-3a·3c·3f·3g, 06 4-6 {@code proposals}·{@code
 * /api/proposals/{id}/agree}·{@code /dispute}·{@code /withdraw} 오류 칸, 03 2장 E 상태 그림, 03 1-2 "합의 뒤 새
 * 제안"·"철회"·"합의 대기", 03 5장 불변식 2, decisions 2026-11-19(이견 사유 필수)·2026-11-29(본 안, 철회, 합의 대기이면 기다리는 안이
 * 있다).
 */
class ProposalTransitionsTest {

  private static final Instant NOW = Instant.parse("2026-11-26T00:00:00Z");
  private static final UUID ROOM = UUID.randomUUID();
  private static final AgendaRef AGENDA =
      new AgendaRef(AgendaKind.REPAIR_BURDEN, UUID.randomUUID());

  private final ProposalTransitions rules = new ProposalTransitions();

  @Test
  void 기다리는_안이_없으면_새_제안만_가능하다() {
    ProposalState now =
        new ProposalState(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 0L), null);

    assertThat(rules.available(now, PartySide.TENANT)).containsExactly(ActionType.PROPOSE);
    assertThat(rules.available(now, null)).isEmpty();
    assertThat(rules.available(rules.initial(), PartySide.TENANT)).isEmpty();
  }

  @Test
  void 내_안은_바꾸거나_거두고_상대_안에는_동의하거나_이견을_남긴다() {
    ProposalState now =
        waitingFor(UUID.randomUUID(), PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertThat(rules.available(now, PartySide.LANDLORD))
        .containsExactly(ActionType.PROPOSE, ActionType.WITHDRAW);
    assertThat(rules.available(now, PartySide.TENANT))
        .containsExactly(ActionType.COUNTER, ActionType.AGREE, ActionType.DISPUTE_PROPOSAL);
  }

  @Test
  void 기다리는_안의_합이_기준_금액과_다르면_동의는_할_수_없다() {
    ProposalState now =
        waitingFor(UUID.randomUUID(), PartySide.LANDLORD, 82_000, false, null, 92_000L);

    assertThat(rules.available(now, PartySide.TENANT))
        .containsExactly(ActionType.COUNTER, ActionType.DISPUTE_PROPOSAL);
  }

  @Test
  void 합의_없는_정산_항목은_낸_측도_철회할_수_없다() {
    UUID proposal = UUID.randomUUID();
    AgendaRef item = new AgendaRef(AgendaKind.SETTLEMENT_ITEM, UUID.randomUUID());
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, item, AgendaStatus.PENDING, proposal, null, null),
            new ProposalState.Waiting(proposal, PartySide.LANDLORD, 1_000, false));

    assertThat(rules.available(now, PartySide.LANDLORD)).containsExactly(ActionType.PROPOSE);
    assertThat(rules.available(now, PartySide.TENANT))
        .containsExactly(ActionType.COUNTER, ActionType.AGREE, ActionType.DISPUTE_PROPOSAL);
  }

  @Test
  @Tag("invariant-02")
  void 상대가_기다리는_안에_동의하면_합의된다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    ProposalState next = rules.apply(now, agree(PartySide.TENANT, proposal));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, proposal, 82_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 비용_없음_안에_동의하면_비용_없음이_된다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 0, true, null, 0L);

    ProposalState next = rules.apply(now, agree(PartySide.TENANT, proposal));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NO_COST, null, proposal, 0L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 합의_뒤_바꾸자는_안에_동의하면_새_합의가_된다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, change, agreed, 82_000L),
            new ProposalState.Waiting(change, PartySide.LANDLORD, 82_000, false));

    ProposalState next = rules.apply(now, agree(PartySide.TENANT, change));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, change, 82_000L));
  }

  @Test
  @Tag("invariant-02")
  void MONEY_3c_내_제안에는_내가_동의할_수_없다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, agree(PartySide.LANDLORD, proposal)), ErrorCode.OWN_PROPOSAL);
  }

  @Test
  @Tag("invariant-02")
  void 미확인이나_통지_같은_서버_행동으로는_합의가_생기지_않는다() {
    // 합의는 낸 측의 제안과 상대 측의 동의가 모두 있을 때만 생긴다. 미확인으로는 절대 생기지 않는다(03 5장 불변식 2)
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    for (ActionType type :
        new ActionType[] {
          ActionType.MARK_UNCONFIRMED,
          ActionType.MARK_UNDELIVERED,
          ActionType.RENOTIFY,
          ActionType.LINK_VIEW
        }) {
      assertError(
          () -> rules.apply(now, entry(type, null, proposal, null)), ErrorCode.INVALID_STATE);
    }
  }

  @Test
  void MONEY_3a_나눈_금액의_합이_전체_금액과_다르면_동의할_수_없다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 92_000L);

    assertError(() -> rules.apply(now, agree(PartySide.TENANT, proposal)), ErrorCode.SUM_MISMATCH);
  }

  @Test
  void 기다리는_안이_아닌_제안에는_동의할_수_없다() {
    UUID waiting = UUID.randomUUID();
    UUID older = UUID.randomUUID();
    ProposalState now = waitingFor(waiting, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, agree(PartySide.TENANT, older)), ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  @Test
  void 미정에서는_기다리는_안이_없어_동의할_수_없다() {
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 82_000L), null);

    assertError(
        () -> rules.apply(now, agree(PartySide.TENANT, UUID.randomUUID())),
        ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  @Test
  void 이견_상태에서는_기다리는_안이_없어_동의할_수_없다() {
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.DISPUTE, null, null, 82_000L), null);

    assertError(
        () -> rules.apply(now, agree(PartySide.TENANT, UUID.randomUUID())),
        ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  // ---- 이견(DISPUTE_PROPOSAL) ----

  @Test
  void 상대가_기다리는_안에_사유와_함께_이견을_남기면_이견이_된다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    ProposalState next = rules.apply(now, dispute(PartySide.TENANT, proposal, "제 잘못이 아니에요"));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.DISPUTE, null, null, 82_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 합의_뒤_바꾸자는_안에_이견을_남기면_합의는_그대로다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState now = waitingFor(change, PartySide.LANDLORD, 50_000, false, agreed, 82_000L);

    ProposalState next = rules.apply(now, dispute(PartySide.TENANT, change, "처음 합의대로 해요"));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, agreed, 82_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 이견에는_사유가_있어야_한다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, dispute(PartySide.TENANT, proposal, null)),
        ErrorCode.REASON_REQUIRED);
  }

  @Test
  void 내_제안에는_내가_이견을_남길_수_없다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, dispute(PartySide.LANDLORD, proposal, "다시 생각해 보니")),
        ErrorCode.OWN_PROPOSAL);
  }

  @Test
  void 기다리는_안이_아닌_제안에는_이견을_남길_수_없다() {
    UUID waiting = UUID.randomUUID();
    ProposalState now = waitingFor(waiting, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, dispute(PartySide.TENANT, UUID.randomUUID(), "달라요")),
        ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  @Test
  void 미정에서는_기다리는_안이_없어_이견을_남길_수_없다() {
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 82_000L), null);

    assertError(
        () -> rules.apply(now, dispute(PartySide.TENANT, UUID.randomUUID(), "달라요")),
        ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  @Test
  void 이견_상태에서는_기다리는_안이_없어_다시_이견을_남길_수_없다() {
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.DISPUTE, null, null, 82_000L), null);

    assertError(
        () -> rules.apply(now, dispute(PartySide.TENANT, UUID.randomUUID(), "달라요")),
        ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  // ---- 제안(PROPOSE): 기다리는 안이 없을 때만 받는다(decisions 2026-11-26) ----

  @Test
  void 미정에서_제안하면_합의_대기가_된다() {
    ProposalState now = proposing(AgendaStatus.NONE, null, 82_000L, 82_000, false);

    ProposalState next = rules.apply(now, propose(PartySide.LANDLORD));

    // 새 제안의 ID는 저장할 때 생겨서 head의 기다리는 안은 save가 채운다
    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.PENDING, null, null, 82_000L));
    assertThat(next.draft()).isEqualTo(new ProposalState.Draft(82_000, false));
  }

  @Test
  void 이견_뒤_새_제안은_합의_대기가_된다() {
    ProposalState now = proposing(AgendaStatus.DISPUTE, null, 82_000L, 82_000, false);

    ProposalState next = rules.apply(now, propose(PartySide.TENANT));

    assertThat(next.head().status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(next.head().agreedProposalId()).isNull();
  }

  @Test
  void MONEY_3d_합의_뒤_새_제안은_합의를_그대로_둔다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now = proposing(AgendaStatus.AGREED, agreed, 82_000L, 82_000, false);

    ProposalState next = rules.apply(now, propose(PartySide.LANDLORD));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, agreed, 82_000L));
  }

  @Test
  void 비용_없음으로_합의한_뒤_새_제안도_합의를_그대로_둔다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now = proposing(AgendaStatus.NO_COST, agreed, 0L, 0, false);

    ProposalState next = rules.apply(now, propose(PartySide.TENANT));

    assertThat(next.head().status()).isEqualTo(AgendaStatus.NO_COST);
    assertThat(next.head().agreedProposalId()).isEqualTo(agreed);
  }

  @Test
  void 금액이_바뀌어_합의가_풀린_뒤에는_새_제안을_받는다() {
    // rebase는 맞지 않는 안을 내리고, 합의도 기다리는 안도 없으면 미정이다(05 2-4 ④, 03 1-2 "합의 대기")
    ProposalState now = proposing(AgendaStatus.NONE, null, 92_000L, 92_000, false);

    ProposalState next = rules.apply(now, propose(PartySide.LANDLORD));

    assertThat(next.head().status()).isEqualTo(AgendaStatus.PENDING);
  }

  @Test
  void MONEY_3a_제안한_금액의_합이_전체_금액과_다르면_SUM_MISMATCH() {
    ProposalState now = proposing(AgendaStatus.NONE, null, 82_000L, 80_000, false);

    assertError(() -> rules.apply(now, propose(PartySide.LANDLORD)), ErrorCode.SUM_MISMATCH);
  }

  @Test
  void 확인된_합이_0이면_비용_없음을_제안할_수_있다() {
    // 02 1-C: 확인된 지불이 없을 때는 비용 없음만 낼 수 있다
    ProposalState now = proposing(AgendaStatus.NONE, null, 0L, 0, true);

    ProposalState next = rules.apply(now, propose(PartySide.LANDLORD));

    assertThat(next.head().status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(next.draft().noCost()).isTrue();
  }

  @Test
  void 확인된_합이_있으면_비용_없음_제안은_SUM_MISMATCH() {
    // 비용 없음은 돈이 들지 않았다는 안이라 rebase의 fits와 같은 기준으로 받는다(#508)
    ProposalState now = proposing(AgendaStatus.NONE, null, 82_000L, 0, true);

    assertError(() -> rules.apply(now, propose(PartySide.LANDLORD)), ErrorCode.SUM_MISMATCH);
  }

  @Test
  void 확인된_합이_있으면_기다리는_비용_없음_안에_동의할_수_없고_버튼도_없다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 0, true, null, 82_000L);

    assertError(() -> rules.apply(now, agree(PartySide.TENANT, proposal)), ErrorCode.SUM_MISMATCH);
    assertThat(rules.available(now, PartySide.TENANT))
        .containsExactly(ActionType.COUNTER, ActionType.DISPUTE_PROPOSAL);
  }

  @Test
  void 확인된_합이_0이면_기다리는_비용_없음_안에_동의해_비용_없음이다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 0, true, null, 0L);

    assertThat(rules.available(now, PartySide.TENANT))
        .containsExactly(ActionType.COUNTER, ActionType.AGREE, ActionType.DISPUTE_PROPOSAL);
    assertThat(rules.apply(now, agree(PartySide.TENANT, proposal)).head().status())
        .isEqualTo(AgendaStatus.NO_COST);
  }

  @Test
  void 기다리는_안이_있는데_본_안_없이_제안하면_누구든_NOT_CURRENT_PROPOSAL() {
    // Draft(합계, 비용 없음)는 본 안(seenProposalId)이 없는 제안이다(decisions 2026-11-29)
    UUID waiting = UUID.randomUUID();
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.PENDING, waiting, null, 82_000L),
            new ProposalState.Waiting(waiting, PartySide.LANDLORD, 82_000, false),
            new ProposalState.Draft(82_000, false));

    assertError(
        () -> rules.apply(now, propose(PartySide.LANDLORD)), ErrorCode.NOT_CURRENT_PROPOSAL);
    assertError(() -> rules.apply(now, propose(PartySide.TENANT)), ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  @Test
  void 본_안이_지금과_다르면_합계보다_먼저_NOT_CURRENT_PROPOSAL() {
    UUID waiting = UUID.randomUUID();
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.PENDING, waiting, null, 82_000L),
            new ProposalState.Waiting(waiting, PartySide.LANDLORD, 82_000, false),
            new ProposalState.Draft(1, false));

    assertError(() -> rules.apply(now, propose(PartySide.TENANT)), ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  // ---- 철회(WITHDRAW): 03 1-2 "철회"·"합의 대기", 03 E "제안 철회", 06 MONEY-3g ----

  @Test
  void 합의_전_내_안을_거두면_미정이_되고_기다리는_안이_비워진다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    ProposalState next = rules.apply(now, withdraw(PartySide.LANDLORD, proposal));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 82_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 합의_뒤_바꾸자는_안을_거두면_합의는_그대로다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState now = waitingFor(change, PartySide.TENANT, 82_000, false, agreed, 82_000L);

    ProposalState next = rules.apply(now, withdraw(PartySide.TENANT, change));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, agreed, 82_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 비용_없음으로_합의한_뒤_바꾸자는_안을_거두면_비용_없음_그대로다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.NO_COST, change, agreed, 82_000L),
            new ProposalState.Waiting(change, PartySide.LANDLORD, 82_000, false));

    ProposalState next = rules.apply(now, withdraw(PartySide.LANDLORD, change));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NO_COST, null, agreed, 82_000L));
  }

  @Test
  void 정산_항목은_합의가_없으면_거두지_못하고_합의_뒤_바꾸자는_안만_거둔다() {
    // 정산 항목에는 미정이 없고 안이 곧 내용이라, 거두면 빈 항목이 남는다(decisions 2026-11-30)
    AgendaRef item = new AgendaRef(AgendaKind.SETTLEMENT_ITEM, UUID.randomUUID());
    UUID first = UUID.randomUUID();
    ProposalState pending =
        new ProposalState(
            new AgendaState(ROOM, item, AgendaStatus.PENDING, first, null, null),
            new ProposalState.Waiting(first, PartySide.LANDLORD, 50_000, false));

    assertError(
        () -> rules.apply(pending, withdraw(PartySide.LANDLORD, first)), ErrorCode.INVALID_STATE);

    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState changing =
        new ProposalState(
            new AgendaState(ROOM, item, AgendaStatus.AGREED, change, agreed, null),
            new ProposalState.Waiting(change, PartySide.LANDLORD, 40_000, false));

    assertThat(rules.apply(changing, withdraw(PartySide.LANDLORD, change)).head())
        .isEqualTo(new AgendaState(ROOM, item, AgendaStatus.AGREED, null, agreed, null));
  }

  @Test
  void 상대_안은_거둘_수_없다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now = waitingFor(proposal, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, withdraw(PartySide.TENANT, proposal)),
        ErrorCode.NOT_COUNTERPART_SIDE);
  }

  @Test
  void 기다리는_안이_아닌_제안은_측보다_먼저_NOT_CURRENT_PROPOSAL() {
    UUID waiting = UUID.randomUUID();
    ProposalState now = waitingFor(waiting, PartySide.LANDLORD, 82_000, false, null, 82_000L);

    assertError(
        () -> rules.apply(now, withdraw(PartySide.TENANT, UUID.randomUUID())),
        ErrorCode.NOT_CURRENT_PROPOSAL);
    assertError(
        () -> rules.apply(now, withdraw(PartySide.LANDLORD, UUID.randomUUID())),
        ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  @Test
  void 기다리는_안이_없으면_거둘_안이_없다() {
    for (AgendaStatus status :
        new AgendaStatus[] {AgendaStatus.NONE, AgendaStatus.DISPUTE, AgendaStatus.AGREED}) {
      UUID agreed = status == AgendaStatus.AGREED ? UUID.randomUUID() : null;
      ProposalState now =
          new ProposalState(new AgendaState(ROOM, AGENDA, status, null, agreed, 82_000L), null);

      assertError(
          () -> rules.apply(now, withdraw(PartySide.LANDLORD, UUID.randomUUID())),
          ErrorCode.NOT_CURRENT_PROPOSAL);
    }
  }

  // ---- [바꾸기]: 본 안이 지금 기다리는 내 안(06 MONEY-3f, decisions 2026-11-29) ----

  @Test
  void MONEY_3f_기다리는_내_안을_보고_제안하면_바꾸기이고_상태는_그대로다() {
    UUID mine = UUID.randomUUID();
    ProposalState now = replacing(mine, PartySide.LANDLORD, null, 82_000, mine);

    ProposalState next = rules.apply(now, propose(PartySide.LANDLORD));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.PENDING, null, null, 82_000L));
    assertThat(next.draft().replacesId()).isEqualTo(mine);
    assertThat(next.waiting()).isNull();
  }

  @Test
  void MONEY_3f_합의_뒤_바꾸자는_안을_바꿔도_합의는_그대로다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState now = replacing(change, PartySide.TENANT, agreed, 82_000, change);

    ProposalState next = rules.apply(now, propose(PartySide.TENANT));

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, agreed, 82_000L));
    assertThat(next.draft().replacesId()).isEqualTo(change);
  }

  @Test
  void 새_제안은_바꾼_안이_없다() {
    ProposalState now = proposing(AgendaStatus.NONE, null, 82_000L, 82_000, false);

    ProposalState next = rules.apply(now, propose(PartySide.LANDLORD));

    assertThat(next.draft().replacesId()).isNull();
  }

  @Test
  void 상대_안을_보고_사유_없이_제안하면_REASON_REQUIRED() {
    UUID theirs = UUID.randomUUID();
    ProposalState now = replacing(theirs, PartySide.LANDLORD, null, 82_000, theirs);

    assertError(() -> rules.apply(now, propose(PartySide.TENANT)), ErrorCode.REASON_REQUIRED);
  }

  @Test
  void 상대_안이면_합계보다_먼저_이견_사유를_확인한다() {
    UUID theirs = UUID.randomUUID();
    ProposalState now = replacing(theirs, PartySide.LANDLORD, null, 1, theirs);

    assertError(() -> rules.apply(now, propose(PartySide.TENANT)), ErrorCode.REASON_REQUIRED);
  }

  @Test
  void 바꾸는_안도_합이_다르면_SUM_MISMATCH() {
    UUID mine = UUID.randomUUID();
    ProposalState now = replacing(mine, PartySide.LANDLORD, null, 80_000, mine);

    assertError(() -> rules.apply(now, propose(PartySide.LANDLORD)), ErrorCode.SUM_MISMATCH);
  }

  @Test
  void 기다리는_안이_없는데_본_안이_있으면_NOT_CURRENT_PROPOSAL() {
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, UUID.randomUUID(), 82_000L),
            null,
            new ProposalState.Draft(82_000, false, UUID.randomUUID()));

    assertError(
        () -> rules.apply(now, propose(PartySide.LANDLORD)), ErrorCode.NOT_CURRENT_PROPOSAL);
  }

  // ---- 바탕 금액이 바뀜(rebase): 06 MONEY-3b·3e, 03 1-2 "합의가 풀리는 유일한 경우"·"합의 대기" ----

  @Test
  void MONEY_3b_합의한_안의_합이_새_금액과_다르면_합의가_풀려_미정이다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now = rebasing(AgendaStatus.AGREED, 92_000L, agreedOf(agreed, 82_000), null);

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 92_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 합이_그대로면_받은_head를_그대로_돌려준다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState.Waiting waiting =
        new ProposalState.Waiting(change, PartySide.TENANT, 82_000, false);
    ProposalState now = rebasing(AgendaStatus.AGREED, 82_000L, agreedOf(agreed, 82_000), waiting);

    ProposalState next = rules.rebase(now);

    assertThat(next.head()).isEqualTo(now.head());
    assertThat(next.waiting()).isEqualTo(waiting);
  }

  @Test
  void MONEY_3e_합의_전_기다리던_안의_합이_다르면_닫히고_미정이다() {
    UUID proposal = UUID.randomUUID();
    ProposalState now =
        rebasing(
            AgendaStatus.PENDING,
            92_000L,
            null,
            new ProposalState.Waiting(proposal, PartySide.LANDLORD, 82_000, false));

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 92_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void MONEY_3e_합의가_풀리면_합이_다른_바꾸자는_안도_닫힌다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now =
        rebasing(
            AgendaStatus.AGREED,
            92_000L,
            agreedOf(agreed, 82_000),
            new ProposalState.Waiting(UUID.randomUUID(), PartySide.TENANT, 82_000, false));

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 92_000L));
  }

  @Test
  void 합의는_맞고_바꾸자는_안만_다르면_그_안만_닫는다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now =
        rebasing(
            AgendaStatus.AGREED,
            82_000L,
            agreedOf(agreed, 82_000),
            new ProposalState.Waiting(UUID.randomUUID(), PartySide.TENANT, 92_000, false));

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, agreed, 82_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 비용_없음_합의는_확인된_합이_0이_아니게_되면_풀려_미정이다() {
    // 비용 없음은 돈이 들지 않았다는 합의라 확인된 지불이 생기면 전제가 깨진다(02 1-I, #484 리뷰)
    UUID agreed = UUID.randomUUID();
    ProposalState now =
        rebasing(AgendaStatus.NO_COST, 92_000L, new ProposalState.Agreed(agreed, 0, true), null);

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 92_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 비용_없음_합의는_확인된_합이_0이면_그대로다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now =
        rebasing(AgendaStatus.NO_COST, 0L, new ProposalState.Agreed(agreed, 0, true), null);

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NO_COST, null, agreed, 0L));
  }

  @Test
  void 합의가_풀리면_비용_없음을_기다리는_안도_닫혀_미정이다() {
    UUID agreed = UUID.randomUUID();
    UUID change = UUID.randomUUID();
    ProposalState.Waiting waiting = new ProposalState.Waiting(change, PartySide.TENANT, 0, true);
    ProposalState now = rebasing(AgendaStatus.AGREED, 92_000L, agreedOf(agreed, 82_000), waiting);

    ProposalState next = rules.rebase(now);

    assertThat(next.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 92_000L));
    assertThat(next.waiting()).isNull();
  }

  @Test
  void 안이_없는_미정과_이견은_그대로다() {
    for (AgendaStatus status : new AgendaStatus[] {AgendaStatus.NONE, AgendaStatus.DISPUTE}) {
      ProposalState now = rebasing(status, 92_000L, null, null);

      assertThat(rules.rebase(now).head()).isEqualTo(now.head());
    }
  }

  @Test
  void 합의가_있는데_그_요약_없이_부르면_코드_버그다() {
    ProposalState now =
        new ProposalState(
            new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, UUID.randomUUID(), 92_000L),
            null);

    assertThatThrownBy(() -> rules.rebase(now)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 기준_금액이_없는_안건은_rebase하지_않는다() {
    ProposalState now = rebasing(AgendaStatus.NONE, null, null, null);

    assertThatThrownBy(() -> rules.rebase(now)).isInstanceOf(IllegalStateException.class);
  }

  // ---- 다시 쌓기의 보정(beforeReplayedPropose): rebase가 행동 없이 닫은 기다리던 안 ----

  @Test
  void 기다리는_안이_남은_채_새_제안을_다시_쌓으면_그_안을_비우고_미정으로_둔다() {
    UUID closed = UUID.randomUUID();
    ProposalState now = waitingFor(closed, PartySide.LANDLORD, 82_000, false, null, null);

    ProposalState before = rules.beforeReplayedPropose(now, null);

    assertThat(before.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, null));
    assertThat(before.waiting()).isNull();
  }

  @Test
  void 합의가_있으면_기다리던_안만_비우고_합의는_그대로_둔다() {
    UUID agreed = UUID.randomUUID();
    ProposalState now =
        waitingFor(UUID.randomUUID(), PartySide.TENANT, 50_000, false, agreed, null);

    ProposalState before = rules.beforeReplayedPropose(now, null);

    assertThat(before.head())
        .isEqualTo(new AgendaState(ROOM, AGENDA, AgendaStatus.AGREED, null, agreed, null));
    assertThat(before.waiting()).isNull();
  }

  @Test
  void 바꾸기거나_기다리는_안이_없으면_그대로다() {
    UUID mine = UUID.randomUUID();
    ProposalState waiting = waitingFor(mine, PartySide.LANDLORD, 82_000, false, null, null);
    ProposalState none =
        new ProposalState(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, null), null);

    assertThat(rules.beforeReplayedPropose(waiting, mine)).isSameAs(waiting);
    assertThat(rules.beforeReplayedPropose(none, null)).isSameAs(none);
  }

  /** 바탕 금액이 바뀐 안건. 합의한 안이 있으면 head와 요약에 함께 둔다({@code loadForRebase}와 같음). */
  // ---- 수리 건 금액으로 다시 맞추기(06 SET-2c) ----

  private static final AgendaRef ITEM =
      new AgendaRef(AgendaKind.SETTLEMENT_ITEM, UUID.randomUUID());

  private static ProposalState item(
      AgendaStatus status, UUID current, PartySide currentBy, boolean exclude, UUID agreed) {
    return new ProposalState(
        new AgendaState(ROOM, ITEM, status, current, agreed, null),
        current == null
            ? null
            : new ProposalState.Waiting(current, currentBy, 65_000, false, exclude),
        new ProposalState.Draft(50_000, false));
  }

  @Test
  void SET_2c_합의한_항목은_합의가_풀리고_새_안을_기다리는_확인_대기다() {
    ProposalState next =
        rules.fromSource(
            item(AgendaStatus.AGREED, null, null, false, UUID.randomUUID()), PartySide.TENANT);

    assertThat(next.head().status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(next.head().agreedProposalId()).isNull();
    assertThat(next.head().currentProposalId()).isNull();
    assertThat(next.draft().replacesId()).isNull();
  }

  @Test
  void SET_2c_같은_측의_금액_안이_기다리면_그_안을_바꾼다() {
    UUID mine = UUID.randomUUID();

    ProposalState next =
        rules.fromSource(
            item(AgendaStatus.PENDING, mine, PartySide.LANDLORD, false, null), PartySide.LANDLORD);

    assertThat(next.draft().replacesId()).isEqualTo(mine);
  }

  @Test
  void SET_2c_상대_안이나_빼기_안이_기다리면_바꾸지_않고_새_안이다() {
    UUID theirs = UUID.randomUUID();
    assertThat(
            rules
                .fromSource(
                    item(AgendaStatus.PENDING, theirs, PartySide.TENANT, false, null),
                    PartySide.LANDLORD)
                .draft()
                .replacesId())
        .isNull();
    assertThat(
            rules
                .fromSource(
                    item(AgendaStatus.PENDING, theirs, PartySide.LANDLORD, true, null),
                    PartySide.LANDLORD)
                .draft()
                .replacesId())
        .isNull();
  }

  @Test
  void SET_2c_제외된_항목은_다시_맞추지_않는다() {
    assertError(
        () ->
            rules.fromSource(
                item(AgendaStatus.EXCLUDED, null, null, false, UUID.randomUUID()),
                PartySide.TENANT),
        ErrorCode.INVALID_STATE);
    ProposalState excluded = item(AgendaStatus.EXCLUDED, null, null, false, UUID.randomUUID());
    assertThat(rules.releaseForSource(excluded)).isSameAs(excluded);
  }

  @Test
  void SET_2c_정산_항목이_아니면_부르는_쪽의_버그다() {
    ProposalState repair =
        new ProposalState(new AgendaState(ROOM, AGENDA, AgendaStatus.NONE, null, null, 0L), null);
    assertThatThrownBy(() -> rules.fromSource(repair, PartySide.TENANT))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> rules.releaseForSource(repair))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void SET_2c_서버_PROPOSE를_다시_쌓으면_같은_전이다() {
    ProposalState now = item(AgendaStatus.AGREED, null, null, false, UUID.randomUUID());
    ActionEntry server =
        new ActionEntry(
            null,
            ROOM,
            0,
            ActionType.PROPOSE,
            null,
            "server",
            null,
            null,
            ActionTarget.of(TargetKind.PROPOSAL, UUID.randomUUID()),
            null,
            null,
            null,
            Map.of(
                ProposalTransitions.SOURCE,
                ProposalTransitions.FROM_REPAIR,
                ProposalTransitions.SOURCE_SIDE,
                "TENANT"),
            NOW);

    assertThat(rules.apply(now, server)).isEqualTo(rules.fromSource(now, PartySide.TENANT));

    ProposalState withPendingLandlordProposal =
        item(AgendaStatus.PENDING, UUID.randomUUID(), PartySide.LANDLORD, false, null);
    ProposalState next = rules.apply(withPendingLandlordProposal, server);
    assertThat(next.head().status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(next.head().currentProposalId()).isNull();
    assertThat(next.draft().replacesId()).isNull();
  }

  @Test
  void SET_2c_수리_건_돈이_미정이면_합의와_기다리던_안을_비운_확인_대기다() {
    ProposalState next =
        rules.releaseForSource(
            item(
                AgendaStatus.AGREED,
                UUID.randomUUID(),
                PartySide.TENANT,
                false,
                UUID.randomUUID()));

    assertThat(next.head().status()).isEqualTo(AgendaStatus.PENDING);
    assertThat(next.head().agreedProposalId()).isNull();
    assertThat(next.head().currentProposalId()).isNull();
    assertThat(next.waiting()).isNull();
  }

  @Test
  void SET_2c_합의도_기다리는_안도_없으면_그대로다() {
    ProposalState disputed = item(AgendaStatus.DISPUTE, null, null, false, null);
    assertThat(rules.releaseForSource(disputed)).isSameAs(disputed);
  }

  private static ProposalState rebasing(
      AgendaStatus status,
      Long requiredTotal,
      ProposalState.Agreed agreed,
      ProposalState.Waiting waiting) {
    return new ProposalState(
        new AgendaState(
            ROOM,
            AGENDA,
            status,
            waiting == null ? null : waiting.id(),
            agreed == null ? null : agreed.id(),
            requiredTotal),
        waiting,
        null,
        agreed);
  }

  private static ProposalState.Agreed agreedOf(UUID id, long total) {
    return new ProposalState.Agreed(id, total, false);
  }

  /** 기준 금액 82,000인 안건에서 {@code waiting}이 기다리는 중에 그 안을 본 채로 이 합계로 제안하는 중. */
  private static ProposalState replacing(
      UUID waiting, PartySide proposedBy, UUID agreed, long total, UUID seen) {
    AgendaStatus status = agreed == null ? AgendaStatus.PENDING : AgendaStatus.AGREED;
    return new ProposalState(
        new AgendaState(ROOM, AGENDA, status, waiting, agreed, 82_000L),
        new ProposalState.Waiting(waiting, proposedBy, 82_000, false),
        new ProposalState.Draft(total, false, seen));
  }

  /** 기다리는 안이 없는 안건에 이 내용으로 제안하는 중. */
  private static ProposalState proposing(
      AgendaStatus status, UUID agreed, Long requiredTotal, long total, boolean noCost) {
    return new ProposalState(
        new AgendaState(ROOM, AGENDA, status, null, agreed, requiredTotal),
        null,
        new ProposalState.Draft(total, noCost));
  }

  /** 제안은 새 기록을 만드는 행동이라 저장 전에는 대상이 없다({@code ActionPipeline.create}). */
  private static ActionEntry propose(PartySide side) {
    return new ActionEntry(
        null,
        ROOM,
        0,
        ActionType.PROPOSE,
        side,
        "k",
        null,
        null,
        null,
        null,
        null,
        null,
        Map.of(),
        NOW);
  }

  /** 합의 대기: head가 이 안을 가리키고 아직 합의가 없다(또는 {@code agreed}가 있다). */
  private static ProposalState waitingFor(
      UUID proposal,
      PartySide proposedBy,
      long total,
      boolean noCost,
      UUID agreed,
      Long requiredTotal) {
    AgendaStatus status = agreed == null ? AgendaStatus.PENDING : AgendaStatus.AGREED;
    return new ProposalState(
        new AgendaState(ROOM, AGENDA, status, proposal, agreed, requiredTotal),
        new ProposalState.Waiting(proposal, proposedBy, total, noCost));
  }

  private static ActionEntry agree(PartySide side, UUID proposal) {
    return entry(ActionType.AGREE, side, proposal, null);
  }

  /** 낸 쪽이 답 전에 거둔다. 사유는 없다(06 4-6 {@code /withdraw} 본문 없음). */
  private static ActionEntry withdraw(PartySide side, UUID proposal) {
    return entry(ActionType.WITHDRAW, side, proposal, null);
  }

  /** 이견 사유는 행동 기록의 {@code reason}에 남는다(decisions 2026-11-19). */
  private static ActionEntry dispute(PartySide side, UUID proposal, String reason) {
    return entry(ActionType.DISPUTE_PROPOSAL, side, proposal, reason);
  }

  private static ActionEntry entry(ActionType type, PartySide side, UUID proposal, String reason) {
    return new ActionEntry(
        null,
        ROOM,
        0,
        type,
        side,
        "k",
        null,
        null,
        ActionTarget.of(TargetKind.PROPOSAL, proposal),
        null,
        null,
        reason,
        Map.of(),
        NOW);
  }

  private static void assertError(Runnable call, ErrorCode expected) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(expected));
  }
}
