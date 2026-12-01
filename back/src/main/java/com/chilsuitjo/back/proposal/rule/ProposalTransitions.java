package com.chilsuitjo.back.proposal.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 돈 안건 규칙(03 1-2·E, 03 G-1 "돈 안건 장치 하나"). 수리비 부담·정산 항목·보증금이 같이 쓴다. 순수 함수다: Repository·Clock·다른 서비스를
 * 부르지 않는다(04 4-0).
 *
 * <p>사람 행동은 제안({@code PROPOSE}, 내 안 [바꾸기] 포함)·동의({@code AGREE})·이견({@code
 * DISPUTE_PROPOSAL})·역제안({@code COUNTER})·철회({@code WITHDRAW})이고 {@link #apply}로 받는다. 바탕 금액이 바뀌는 것은
 * 원인 행동에 딸린 서버 일이라 {@link #rebase}로 따로 받는다 (decisions 2026-11-17).
 *
 * <p>기다림이 끝나는 일(동의·이견·철회·금액이 바뀌어 닫힘)은 늘 head의 기다리는 안({@code currentProposalId})을 비운다. {@code
 * ProposalStateStore}가 기다리는 안을 이 칸만으로 정하기 때문이다. 그리고 <b>합의 대기({@code PENDING})이면 기다리는 안이 있다</b>
 * (decisions 2026-11-29): 기다리는 안이 없어지면 합의가 있으면 합의 상태, 없으면 미정이고 이견으로 끝났으면 이견이다.
 */
@Component
public class ProposalTransitions implements Transitions<ProposalState> {

  /** 아무 행동도 없을 때. head는 안건 주인이 만들 때 정하므로 비어 있다. */
  @Override
  public ProposalState initial() {
    return new ProposalState(null, null);
  }

  /** 수리 건 금액으로 다시 묻는 서버 {@code PROPOSE}의 payload 키(06 SET-2c). 값은 {@link #FROM_REPAIR}. */
  public static final String SOURCE = "source";

  /** {@link #SOURCE}의 값: 수리 건에서 온 정산 항목을 수리 건 금액에 맞춘 안. */
  public static final String FROM_REPAIR = "REPAIR";

  /** 수리 건 금액으로 다시 묻는 서버 {@code PROPOSE}의 payload 키: 안을 낸 측으로 남긴 측(원인 행동을 한 측). */
  public static final String SOURCE_SIDE = "side";

  @Override
  public ProposalState apply(ProposalState now, ActionEntry action) {
    return switch (action.type()) {
      case PROPOSE ->
          isFromSource(action)
              ? fromSource(
                  now, PartySide.valueOf(String.valueOf(action.payload().get(SOURCE_SIDE))))
              : propose(now, action);
      case COUNTER -> propose(now, action);
      case AGREE -> agree(now, action);
      case DISPUTE_PROPOSAL -> dispute(now, action);
      case WITHDRAW -> withdraw(now, action);
      default -> throw new BusinessException(ErrorCode.INVALID_STATE);
    };
  }

  /**
   * 지금 안과 당사자 측을 기준으로 가능한 행동. 호실 단위 거절은 호출자가 {@code RoomGate}로 확인한다. 제안의 줄과 이견 사유는 실제 요청에서 검사한다.
   */
  public List<ActionType> available(ProposalState now, PartySide side) {
    if (now.head() == null || side == null) {
      return List.of();
    }

    List<ActionType> result = new ArrayList<>();
    ProposalState.Waiting waiting = now.waiting();
    boolean counterpartWaiting = waiting != null && isCounterpart(waiting, side);
    if (now.head().status() != AgendaStatus.EXCLUDED) {
      if (!counterpartWaiting) {
        result.add(ActionType.PROPOSE);
      } else if (supportsCounter(now.head())) {
        result.add(ActionType.COUNTER);
      }
    }
    if (counterpartWaiting) {
      if (hasMatchingSum(waiting.noCost(), waiting.total(), now.head().requiredTotal())) {
        result.add(ActionType.AGREE);
      }
      result.add(ActionType.DISPUTE_PROPOSAL);
    }
    if (waiting != null && withdrawRejection(now.head(), waiting, side) == null) {
      result.add(ActionType.WITHDRAW);
    }
    return List.copyOf(result);
  }

  /**
   * 바탕 금액이 같이 확인돼 바뀌었을 때(03 E "(자동) 지불 합계 변경", 06 MONEY-3b·3e). 비교하는 금액은 {@code
   * head.requiredTotal()}이다 (head 저장소가 payment에서 읽은 확인된 합, decisions 2026-11-24 "값의 출처를 하나로"). 합이 이
   * 금액과 맞지 않는 안을 모두 내린다 (decisions 2026-11-29):
   *
   * <ul>
   *   <li>합의한 안의 합이 다르면 합의를 푼다. 이전 합의는 제안 행과 동의 행동으로 참고로 남는다(05 {@code proposal} ④)
   *   <li>기다리는 안의 합이 다르면 합의 전후와 상관없이 닫는다. 저장하는 쪽이 그 응답 요청을 {@code AMOUNT_CHANGED}로 닫는다
   *   <li>비용 없음 안(합의든 기다리는 안이든)은 돈이 들지 않았다는 안이라 확인된 합이 0일 때만 맞는다. 확인된 지불이 생기면 다른 안처럼 풀거나 닫는다(#484
   *       리뷰)
   * </ul>
   *
   * <p>상태는 "합의 대기이면 기다리는 안이 있다"를 따른다: 합의가 남으면 그 상태, 기다리는 안만 남으면 합의 대기, 처음부터 둘 다 없었으면(미정·이견) 그대로, 그
   * 밖에는 미정이다. 맞지 않는 안이 없으면 받은 head를 그대로 돌려준다({@code PaymentAmountConfirmed}는 금액이 그대로여도 나옴).
   *
   * @param now {@code ProposalStateStore.loadForRebase}가 읽은 상태({@link ProposalState#agreed()}를 채움)
   * @return 다음 상태. {@code draft}·{@code agreed}는 비운다
   * @throws IllegalStateException 기준 금액이 없는 안건이거나 합의가 있는데 그 요약이 없으면(부르는 쪽의 버그)
   */
  public ProposalState rebase(ProposalState now) {
    AgendaState head = now.head();
    Long required = head.requiredTotal();
    if (required == null) {
      throw new IllegalStateException("기준 금액이 없는 안건은 금액이 바뀌지 않아요: " + head.agenda());
    }
    ProposalState.Agreed agreed = now.agreed();
    if (head.agreedProposalId() != null
        && (agreed == null || !agreed.id().equals(head.agreedProposalId()))) {
      throw new IllegalStateException(
          "합의한 안의 요약 없이 rebase를 불렀어요. ProposalStateStore.loadForRebase로 읽어 주세요");
    }
    boolean keepsAgreed = agreed != null && fits(agreed.noCost(), agreed.total(), required);
    ProposalState.Waiting waiting = now.waiting();
    boolean keepsWaiting = waiting != null && fits(waiting.noCost(), waiting.total(), required);
    if ((agreed == null || keepsAgreed) && (waiting == null || keepsWaiting)) {
      return new ProposalState(head, waiting);
    }
    UUID agreedId = keepsAgreed ? agreed.id() : null;
    ProposalState.Waiting nextWaiting = keepsWaiting ? waiting : null;
    AgendaStatus status;
    if (agreedId != null) {
      status = head.status();
    } else if (nextWaiting != null) {
      status = AgendaStatus.PENDING;
    } else {
      status = AgendaStatus.NONE;
    }
    return new ProposalState(
        new AgendaState(
            head.roomRecordId(),
            head.agenda(),
            status,
            nextWaiting == null ? null : nextWaiting.id(),
            agreedId,
            required),
        nextWaiting);
  }

  /**
   * 행동을 다시 쌓을 때({@code ProposalService.headAsSeen}) 저장된 제안 하나를 적용하기 바로 앞의 상태. 바탕 금액이 바뀌어 안이 내려간 일은
   * 보이는 지불 [맞아요] 지점에서 {@link #rebase}로 함께 다시 쌓는다(decisions 2026-11-30). 그래도 본 안이 없는 새 제안인데 기다리는 안이
   * 남아 있으면, 그 안은 보이지 않는 일로 닫힌 것이다: 새 제안은 기다리는 안이 없을 때만 받기 때문이다({@link #propose}). 그 안을 비우고, 합의가 없으면
   * 미정으로 둔다("합의 대기이면 기다리는 안이 있다").
   *
   * @param now 지금까지 쌓은 상태
   * @param seenProposalId 바꾼 내 안 또는 역제안에 답한 상대 안. 새 제안이면 null
   * @return 그 제안을 적용할 상태. 고칠 것이 없으면 {@code now} 그대로
   */
  public ProposalState beforeReplayedPropose(ProposalState now, UUID seenProposalId) {
    if (seenProposalId != null || now.waiting() == null) {
      return now;
    }
    AgendaState head = now.head();
    AgendaStatus status = head.agreedProposalId() != null ? head.status() : AgendaStatus.NONE;
    return new ProposalState(withoutWaiting(head, status), null);
  }

  /**
   * 제안을 낸다(03 E "부담 제안"·"바꾸자는 새 제안"·"바꾸기(내 안)", 06 MONEY-3·3f). 화면이 본 기다리는 안({@code
   * seenProposalId})과 함께 온다(decisions 2026-11-29).
   *
   * <ol>
   *   <li>본 안이 지금 기다리는 안과 다르면(한쪽만 비었을 때 포함) {@code NOT_CURRENT_PROPOSAL}. 늦게 온 바꾸기와 두 측의 동시 첫 제안은
   *       여기서 거절된다(03 1-3)
   *   <li>기다리는 안이 상대 안이면 수리비·정산 항목 금액의 역제안만 받는다. 이견 사유가 비어 있으면 {@code REASON_REQUIRED}
   *   <li>줄 금액의 합이 기준 금액과 다르면 {@code SUM_MISMATCH}(06 MONEY-3a). 기준은 {@link #agree}와 같다
   * </ol>
   *
   * <p>기다리는 안이 없으면 새 제안이다: 합의가 있으면(합의됨·비용 없음) 상태와 합의는 그대로이고 새 안은 바꾸자는 안(MONEY-3d), 없으면 합의 대기다. 기다리는
   * 안이 내 안이면 [바꾸기]다: 상태와 합의는 그대로이고 돌려주는 {@code draft}에 바꾼 안({@link
   * ProposalState.Draft#replacesId()})을 채운다. 줄이 이전 안과 같아도 받는다. 새 안의 ID는 저장할 때 생겨서 head의 기다리는 안은 비워
   * 두고 {@code ProposalStateStore}가 채운다. 역제안도 기존 합의를 유지하고 새 안으로 답할 차례만 넘긴다.
   */
  private static ProposalState propose(ProposalState now, ActionEntry action) {
    ProposalState.Draft draft = now.draft();
    if (draft == null) {
      throw new IllegalStateException(
          "제안 내용 없이 제안 규칙을 불렀어요. ProposalStateStore.proposing으로 열어 주세요");
    }
    ProposalState.Waiting waiting = now.waiting();
    AgendaState head = now.head();
    if (head.status() == AgendaStatus.EXCLUDED) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    UUID currentId = waiting == null ? null : waiting.id();
    if (!Objects.equals(draft.seenProposalId(), currentId)) {
      throw new BusinessException(ErrorCode.NOT_CURRENT_PROPOSAL);
    }
    boolean counter = waiting != null && isCounterpart(waiting, action.actorSide());
    if (counter) {
      if (!supportsCounter(head) || draft.exclude()) {
        throw new BusinessException(ErrorCode.INVALID_STATE);
      }
      if (action.type() != ActionType.COUNTER
          || action.reason() == null
          || action.reason().isBlank()) {
        throw new BusinessException(ErrorCode.REASON_REQUIRED);
      }
    } else if (action.type() == ActionType.COUNTER) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    requireSum(draft.noCost(), draft.total(), head.requiredTotal());
    if (waiting != null && !counter) {
      return new ProposalState(
          withoutWaiting(head, head.status()), null, draft.replacing(waiting.id()));
    }
    AgendaStatus status = head.agreedProposalId() != null ? head.status() : AgendaStatus.PENDING;
    return new ProposalState(withoutWaiting(head, status), null, draft);
  }

  private static boolean supportsCounter(AgendaState head) {
    return head.agenda().kind() == AgendaKind.REPAIR_BURDEN
        || head.agenda().kind() == AgendaKind.SETTLEMENT_ITEM;
  }

  private static boolean isFromSource(ActionEntry action) {
    return action.payload() != null && FROM_REPAIR.equals(action.payload().get(SOURCE));
  }

  /**
   * 수리 건에서 온 정산 항목을 수리 건 금액에 다시 맞추는 안(03 I "(자동) 수리 건 변경", 06 SET-2c). 사람의 제안과 달리 본 안·차례를 보지 않는다:
   * 원인 행동(수리 건 합의, 지불 확인)에 딸린 서버 일이라 화면이 본 것이 없다.
   *
   * <ul>
   *   <li>합의는 풀리고 확인 대기다. 이전 합의는 제안 행과 동의 행동으로 이력에 남는다
   *   <li>기다리는 안이 같은 측의 금액 안이면 그 안을 바꾸는 것이다(03 1-2 "바꾸기": 같은 요청, 문자는 다시 가지 않음). 돌려주는 {@code draft}에
   *       바꾼 안을 채운다
   *   <li>그 밖의 기다리는 안(상대 측 안, 빼기 안)은 저장하는 쪽이 "금액이 바뀌어 닫힘"으로 닫는다
   * </ul>
   *
   * <p>새 안의 ID는 저장할 때 생겨서 head의 기다리는 안은 비워 두고 {@code ProposalStateStore}가 채운다.
   *
   * @param now 지금 상태. {@code draft}는 있으면 바꾼 안을 채워 돌려주고, 다시 쌓을 때처럼 없으면 null 그대로다
   * @param side 새 안을 낸 측으로 남길 측
   * @throws IllegalStateException 정산 항목 안건이 아니면(부르는 쪽의 버그)
   * @throws BusinessException 제외된 항목이면 {@code INVALID_STATE}
   */
  public ProposalState fromSource(ProposalState now, PartySide side) {
    AgendaState head = now.head();
    if (head.agenda().kind() != AgendaKind.SETTLEMENT_ITEM || side == null) {
      throw new IllegalStateException("수리 건 금액으로 맞추는 안은 정산 항목에만 있어요: " + head.agenda());
    }
    if (head.status() == AgendaStatus.EXCLUDED) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    ProposalState.Waiting waiting = now.waiting();
    UUID replaces =
        waiting != null && !waiting.exclude() && waiting.proposedBy() == side ? waiting.id() : null;
    ProposalState.Draft draft = now.draft() == null ? null : now.draft().replacing(replaces);
    return new ProposalState(
        new AgendaState(head.roomRecordId(), head.agenda(), AgendaStatus.PENDING, null, null, null),
        null,
        draft);
  }

  /**
   * 수리 건 돈이 다시 정해지지 않았을 때(미정·합의 대기·이견) 그 수리 건에서 온 정산 항목의 합의를 풀고 기다리던 안을 닫는다(06 SET-2c, 03 I "후보
   * 계산": 돈이 미정인 수리 건은 확인 대기 칸). 물을 금액이 없어 새 안은 없다: 기다리는 안이 없는 확인 대기(금액 미정)이고, 수리 건 돈이 다시 정해지면
   * {@link #fromSource}로 묻는다. 정산 완료로 기다리던 안이 닫힌 합의 대기와 같은 모양이다. {@link #rebase}처럼 행동이 아니라 원인 행동에 딸린
   * 일이다.
   *
   * @return 다음 상태. 합의도 기다리는 안도 없으면(이미 풀렸거나 이견) {@code now} 그대로
   */
  public ProposalState releaseForSource(ProposalState now) {
    AgendaState head = now.head();
    if (head.agenda().kind() != AgendaKind.SETTLEMENT_ITEM) {
      throw new IllegalStateException("수리 건 금액으로 맞추는 안건은 정산 항목뿐이에요: " + head.agenda());
    }
    if (head.status() == AgendaStatus.EXCLUDED
        || (head.currentProposalId() == null && head.agreedProposalId() == null)) {
      return now;
    }
    return new ProposalState(
        new AgendaState(head.roomRecordId(), head.agenda(), AgendaStatus.PENDING, null, null, null),
        null);
  }

  /**
   * 기다리는 안에 상대가 동의한다(03 E "합의 대기 → 합의됨 / 비용 없음"). 합의는 같은 안에 낸 측의 제안과 상대 측의 동의가 모두 있을 때만 생긴다(03 5장
   * 불변식 2).
   *
   * <ol>
   *   <li>동의한 안이 지금 기다리는 안이 아니면(기다리는 안이 없는 미정·이견 포함) {@code NOT_CURRENT_PROPOSAL}
   *   <li>내가 낸 안이면 {@code OWN_PROPOSAL}(06 MONEY-3c)
   *   <li>나눈 금액의 합이 기준 금액과 다르면 {@code SUM_MISMATCH}(06 MONEY-3a). 비용 없음 안은 확인된 합이 0이 아니면 {@code
   *       SUM_MISMATCH}다({@link #fits}). 기준 금액이 없는 안건(정산 항목·보증금, 빼기 안 포함)은 보지 않는다
   * </ol>
   *
   * <p>합의하면 기다리는 안은 비우고 합의한 안이 이 안이 된다. 합의 뒤 바꾸자는 안에 동의하면 새 합의다(03 1-2). 정산 항목 빼기 안에 동의하면
   * 제외됨({@code EXCLUDED})이고, 그 안이 합의한 안이 된다(03 I "제외 제안 + 상대 확인").
   */
  private static ProposalState agree(ProposalState now, ActionEntry action) {
    ProposalState.Waiting waiting = counterpartsWaiting(now, action);
    AgendaState head = now.head();
    Long required = head.requiredTotal();
    requireSum(waiting.noCost(), waiting.total(), required);
    AgendaStatus status =
        waiting.exclude()
            ? AgendaStatus.EXCLUDED
            : waiting.noCost() ? AgendaStatus.NO_COST : AgendaStatus.AGREED;
    return new ProposalState(
        new AgendaState(head.roomRecordId(), head.agenda(), status, null, waiting.id(), required),
        null);
  }

  /**
   * 기다리는 안에 상대가 이견을 남긴다(03 E "합의 대기 → 이견(사유)"). 사유는 필수이고 행동 기록의 {@code reason}에 남는다(decisions
   * 2026-11-19). 지금 안인지·상대 측인지는 {@link #agree}와 같고, 그다음 사유가 비었거나 공백뿐이면 {@code
   * REASON_REQUIRED}다({@code AnswerSupport}와 같은 기준).
   *
   * <p>기다리는 안은 비운다. 합의가 있었으면(합의 뒤 바꾸자는 안에 이견) 합의와 그 상태({@code AGREED}·{@code NO_COST})를 그대로 둔다(03
   * 1-2 "합의 뒤 새 제안"). 합의가 없었으면 {@code DISPUTE}다.
   */
  private static ProposalState dispute(ProposalState now, ActionEntry action) {
    counterpartsWaiting(now, action);
    if (action.reason() == null || action.reason().isBlank()) {
      throw new BusinessException(ErrorCode.REASON_REQUIRED);
    }
    AgendaState head = now.head();
    AgendaStatus status = head.agreedProposalId() != null ? head.status() : AgendaStatus.DISPUTE;
    return new ProposalState(withoutWaiting(head, status), null);
  }

  /**
   * 낸 쪽이 상대가 답하기 전에 기다리는 안을 거둔다(03 1-2 "철회", 03 E "제안 철회", 06 MONEY-3g). 안건 상태와 상관없이 받는다(합의 대기, 합의
   * 뒤 바꾸자는 안, 미확인 포함).
   *
   * <ol>
   *   <li>거둘 안이 지금 기다리는 안이 아니면(기다리는 안이 없을 때, 이미 동의·바꾸기로 밀려났을 때 포함) {@code NOT_CURRENT_PROPOSAL}
   *   <li>낸 측이 아니면 {@code NOT_COUNTERPART_SIDE}(고친 내용 거두기 {@code CorrectionTransitions}와 같은 코드)
   *   <li>정산 항목인데 합의가 없으면 {@code INVALID_STATE}. 정산 항목에는 미정이 없고 안이 곧 항목 내용이라, 거두면 빈 항목이 남는다. 무르려면
   *       빼기 제안을 낸다(혼자 빼지 못함, 03 I, decisions 2026-11-30)
   * </ol>
   *
   * <p>기다리는 안은 비운다. 합의가 있으면 합의와 그 상태를 그대로 두고, 없으면 미정이다(이견 뒤 낸 안을 거둬도 미정, 이견은 이력에 남음).
   */
  private static ProposalState withdraw(ProposalState now, ActionEntry action) {
    ProposalState.Waiting waiting = currentWaiting(now, action);
    AgendaState head = now.head();
    ErrorCode rejection = withdrawRejection(head, waiting, action.actorSide());
    if (rejection != null) {
      throw new BusinessException(rejection);
    }
    AgendaStatus status = head.agreedProposalId() != null ? head.status() : AgendaStatus.NONE;
    return new ProposalState(withoutWaiting(head, status), null);
  }

  private static ErrorCode withdrawRejection(
      AgendaState head, ProposalState.Waiting waiting, PartySide side) {
    if (isCounterpart(waiting, side)) {
      return ErrorCode.NOT_COUNTERPART_SIDE;
    }
    if (head.agenda().kind() == AgendaKind.SETTLEMENT_ITEM && head.agreedProposalId() == null) {
      return ErrorCode.INVALID_STATE;
    }
    return null;
  }

  /**
   * 합이 기준 금액과 맞는 안인지. 비용 없음 안은 돈이 들지 않았다는 안이라 확인된 합이 0일 때만 맞는다(02 1-I "돈이 들지 않음", #484 리뷰).
   * 제안·동의({@link #requireSum})·버튼({@link #available})·바탕 금액 변경({@link #rebase})이 모두 이 기준을 쓴다(#508).
   */
  private static boolean fits(boolean noCost, long total, long required) {
    return noCost ? required == 0 : total == required;
  }

  /** 합이 기준 금액과 맞지 않으면 {@code SUM_MISMATCH}(06 MONEY-3a). 기준은 {@link #hasMatchingSum}이다. */
  private static void requireSum(boolean noCost, long total, Long required) {
    if (!hasMatchingSum(noCost, total, required)) {
      throw new BusinessException(ErrorCode.SUM_MISMATCH);
    }
  }

  /**
   * 합이 기준 금액과 맞는지. 기준 금액이 없는 안건(정산 항목·보증금)은 보지 않는다. 빼기 안은 정산 항목에만 있어 여기서 따로 보지 않는다(수리비 안건은 빼기를
   * {@code VALIDATION_FAILED}로 막음). 기준 금액이 있으면 {@link #fits}로 본다.
   */
  private static boolean hasMatchingSum(boolean noCost, long total, Long required) {
    return required == null || fits(noCost, total, required);
  }

  /** 기다리는 안을 비우고 상태를 바꾼 head. 합의·기준 금액은 그대로다. */
  private static AgendaState withoutWaiting(AgendaState head, AgendaStatus status) {
    return new AgendaState(
        head.roomRecordId(),
        head.agenda(),
        status,
        null,
        head.agreedProposalId(),
        head.requiredTotal());
  }

  /**
   * 상대가 답할 수 있는 기다리는 안. 지금 기다리는 안이 아니면 {@code NOT_CURRENT_PROPOSAL}({@link #currentWaiting}), 내가 낸
   * 안이면 {@code OWN_PROPOSAL}(06 MONEY-3c).
   */
  private static ProposalState.Waiting counterpartsWaiting(ProposalState now, ActionEntry action) {
    ProposalState.Waiting waiting = currentWaiting(now, action);
    if (!isCounterpart(waiting, action.actorSide())) {
      throw new BusinessException(ErrorCode.OWN_PROPOSAL);
    }
    return waiting;
  }

  private static boolean isCounterpart(ProposalState.Waiting waiting, PartySide side) {
    return waiting.proposedBy() != side;
  }

  /** 행동의 대상 제안이 지금 기다리는 안이면 그 요약. 아니면(기다리는 안이 없는 미정·이견 포함) {@code NOT_CURRENT_PROPOSAL}. */
  private static ProposalState.Waiting currentWaiting(ProposalState now, ActionEntry action) {
    ProposalState.Waiting waiting = now.waiting();
    if (waiting == null || !waiting.id().equals(proposalId(action))) {
      throw new BusinessException(ErrorCode.NOT_CURRENT_PROPOSAL);
    }
    return waiting;
  }

  /** 행동의 대상 제안. 제안 행동인데 대상이 제안이 아니면 부르는 쪽의 버그다. */
  private static UUID proposalId(ActionEntry action) {
    ActionTarget target = action.target();
    if (target == null || target.kind() != TargetKind.PROPOSAL) {
      throw new IllegalArgumentException("제안 행동의 대상은 제안이에요: " + target);
    }
    return target.id();
  }
}
