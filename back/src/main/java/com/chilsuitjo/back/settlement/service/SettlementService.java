package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionStep;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.BatchResult;
import com.chilsuitjo.back.action.dto.PipelineResult;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.global.common.ResidentIdGuard;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.common.dto.AnswerResult;
import com.chilsuitjo.back.global.common.dto.ReasonRequest;
import com.chilsuitjo.back.global.common.dto.RespondRequest;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.ProposalCommand;
import com.chilsuitjo.back.proposal.dto.ProposalResult;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.proposal.service.ProposalService;
import com.chilsuitjo.back.settlement.dto.DepositRequest;
import com.chilsuitjo.back.settlement.dto.ExcludeRequest;
import com.chilsuitjo.back.settlement.dto.FinishConfirmRequest;
import com.chilsuitjo.back.settlement.dto.FinishResult;
import com.chilsuitjo.back.settlement.dto.ItemProposalRequest;
import com.chilsuitjo.back.settlement.dto.ItemRequest;
import com.chilsuitjo.back.settlement.dto.SettlementCreated;
import com.chilsuitjo.back.settlement.dto.TransferRequest;
import com.chilsuitjo.back.settlement.entity.SettlementItem;
import com.chilsuitjo.back.settlement.repository.SettlementItemRepository;
import com.chilsuitjo.back.settlement.repository.SettlementItemStateStore;
import com.chilsuitjo.back.settlement.repository.SettlementRepository;
import com.chilsuitjo.back.settlement.repository.SettlementStateStore;
import com.chilsuitjo.back.settlement.repository.SettlementTransferRepository;
import com.chilsuitjo.back.settlement.repository.TransferStateStore;
import com.chilsuitjo.back.settlement.rule.RepairCandidates;
import com.chilsuitjo.back.settlement.rule.SettlementItemSource;
import com.chilsuitjo.back.settlement.rule.SettlementState;
import com.chilsuitjo.back.settlement.rule.SettlementTransitions;
import com.chilsuitjo.back.settlement.rule.TransferState;
import com.chilsuitjo.back.settlement.rule.TransferTransitions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 정산 행동을 pipeline에 넘긴다. 트랜잭션은 pipeline이 연다(09 3-1 "트랜잭션 경계"): 이 서비스에는 {@code @Transactional}을 두지
 * 않는다.
 */
@Service
@RequiredArgsConstructor
public class SettlementService {

  private final ActionPipeline pipeline;
  private final SettlementStateStore store;
  private final SettlementTransitions rules;
  private final SettlementRepository settlements;
  private final SettlementTransferRepository transfers;
  private final TransferStateStore transferStore;
  private final TransferTransitions transferRules;
  private final ProposalService proposals;
  private final SettlementItemStateStore itemStore;
  private final SettlementItemRepository items;
  private final RoomGateReader gates;
  private final SettlementCandidateReader candidates;

  /** 정산 항목 종류 길이(V1 {@code settlement_item.category varchar(30)}). */
  static final int MAX_CATEGORY = 30;

  /**
   * 정산 항목 직접 입력(06 4-8 {@code items}, SET-2, 03 I "직접 입력"). 한 요청에서 항목 행({@code
   * ADD_SETTLEMENT_ITEM})과 첫 제안({@code PROPOSE}, 금액·방향·사유)을 함께 남기고, 상대에게 확인 요청이 간다. 상대의 답은 {@code
   * POST /api/proposals/{id}/agree}·{@code dispute}다. 방향이 공제·추가가 아니거나 종류가 비었거나 30자를 넘거나 금액이 1보다 작으면
   * {@code VALIDATION_FAILED}, 사유가 없으면 {@code REASON_REQUIRED}(pipeline 전), 없는 정산·당사자가 아니면 {@code
   * NOT_FOUND}, 정산 완료면 {@code SETTLED}다.
   *
   * @return 만든 항목 ID
   */
  public SettlementCreated addItem(
      UUID settlementId, UUID memberId, String idempotencyKey, ItemRequest request) {
    if (request != null && request.repairCaseId() != null) {
      return includeCandidate(settlementId, memberId, idempotencyKey, request);
    }
    if (request == null
        || request.amount() == null
        || request.amount() < 1
        || request.category() == null
        || request.category().isBlank()
        || request.category().codePointCount(0, request.category().length()) > MAX_CATEGORY) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    ResidentIdGuard.check(request.category());
    UUID roomRecordId = roomOf(settlementId);
    SettlementItemStateStore.Adding adding =
        itemStore.addingManual(settlementId, request.category().strip());
    ActionStep<?> propose =
        proposals.proposeStep(
            AgendaKind.SETTLEMENT_ITEM,
            adding::createdId,
            new ProposalCommand(
                List.of(new MoneyLine(request.direction(), null, request.amount())),
                false,
                false,
                request.reason()));
    BatchResult result =
        pipeline.executeAll(
            ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
                .step(ActionStep.creating(ActionType.ADD_SETTLEMENT_ITEM, adding, rules))
                .step(propose));
    return new SettlementCreated(result.first().target().id(), result.first().replayed());
  }

  /** 후보 넣기의 첫 안에 사유를 적지 않았을 때 남기는 사유. 정산 항목 안은 사유가 꼭 있다({@code REASON_REQUIRED}). */
  static final String CANDIDATE_REASON = "수리 건에서 계산한 금액";

  /**
   * 후보가 아닐 때 첫 안 단계를 만들려고 쓰는 줄. 모양 검사(금액 1 이상)만 지나고 저장되지 않는다: 처음 요청은 잠근 뒤 {@code recheck}가 거절하고, 다시
   * 온 요청은 pipeline이 처음 결과로 답한다.
   */
  private static final MoneyLine NEVER_SAVED_LINE = new MoneyLine(LineKind.DEDUCT, null, 1);

  /**
   * 수리 건 후보 넣기(06 4-8 {@code items}의 {@code repairCaseId}, 03 I "후보 넣기", SET-2). 한 요청에서 항목 행({@code
   * INCLUDE_CANDIDATE}, 출처 수리 건)과 첫 제안({@code PROPOSE})을 함께 남긴다. 금액·방향은 받지 않고 조회의 {@code
   * candidates}와 같은 계산으로 서버가 정한다(SET-2a). 사유는 적지 않으면 {@link #CANDIDATE_REASON}이다.
   *
   * <p>금액·방향·종류를 함께 보내면 {@code VALIDATION_FAILED}, 그 수리 건이 지금 후보가 아니면(0원, 돈이 정해지지 않음, 이미 넣음, 보이지 않는
   * 수리 건) {@code INVALID_STATE}다. 후보는 잠그기 전에 세어 첫 안을 만들고, 잠근 뒤 다시 세어 다르면 {@code INVALID_STATE}다(그사이
   * 수리 건 돈이 바뀜). 나머지 오류는 {@link #addItem}과 같다.
   */
  private SettlementCreated includeCandidate(
      UUID settlementId, UUID memberId, String idempotencyKey, ItemRequest request) {
    if (request.direction() != null || request.amount() != null || request.category() != null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    UUID repairCaseId = request.repairCaseId();
    UUID roomRecordId = roomOf(settlementId);
    Optional<RepairCandidates.Amount> seen =
        candidates.openAmount(roomRecordId, settlementId, memberId, repairCaseId);
    Runnable recheck =
        () -> {
          if (seen.isEmpty()
              || !seen.equals(
                  candidates.openAmount(roomRecordId, settlementId, memberId, repairCaseId))) {
            throw new BusinessException(ErrorCode.INVALID_STATE);
          }
        };
    SettlementItemStateStore.Adding adding =
        itemStore.addingCandidate(settlementId, repairCaseId, recheck);
    // 후보가 없어도 단계는 만든다: 같은 키로 다시 온 요청(이미 넣어 후보가 아님)은 pipeline이 처음 결과로 답하고,
    // 처음 요청이면 잠근 뒤 recheck가 INVALID_STATE로 거절한다
    MoneyLine line = seen.map(RepairCandidates.Amount::line).orElse(NEVER_SAVED_LINE);
    String reason =
        request.reason() == null || request.reason().isBlank()
            ? CANDIDATE_REASON
            : request.reason();
    ActionStep<?> propose =
        proposals.proposeStep(
            AgendaKind.SETTLEMENT_ITEM,
            adding::createdId,
            new ProposalCommand(List.of(line), false, false, reason));
    BatchResult result =
        pipeline.executeAll(
            ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
                .step(ActionStep.creating(ActionType.INCLUDE_CANDIDATE, adding, rules))
                .step(propose));
    return new SettlementCreated(result.first().target().id(), result.first().replayed());
  }

  /**
   * 정산 항목 빼기 제안(06 4-8 {@code exclude}, SET-2b). 상대가 확인하기 전에는 빠지지 않고, 상대가 맞아요를 누르면 제외됨이다(03 I). 사유가
   * 없으면 {@code REASON_REQUIRED}, 없는 항목·당사자가 아니면 {@code NOT_FOUND}, 이미 제외됐거나 상대가 낸 안이 답을 기다리면 {@code
   * INVALID_STATE}, 본 안이 지금 기다리는 안과 다르면 {@code NOT_CURRENT_PROPOSAL}이다.
   *
   * @return 만든 제안 ID
   */
  public SettlementCreated proposeExclude(
      UUID itemId, UUID memberId, String idempotencyKey, ExcludeRequest request) {
    UUID roomRecordId = itemRoomOf(itemId);
    ProposalResult result =
        proposals.propose(
            roomRecordId,
            memberId,
            idempotencyKey,
            new AgendaRef(AgendaKind.SETTLEMENT_ITEM, itemId),
            new ProposalCommand(
                List.of(),
                false,
                true,
                request == null ? null : request.reason(),
                request == null ? null : request.seenProposalId()));
    return new SettlementCreated(result.proposalId(), result.replayed());
  }

  /**
   * 정산 항목 [바꾸기](06 4-8 {@code settlement-items/{id}/proposals}, SET-2d·2e). 금액·방향·사유가 한 새 제안이다: 답
   * 전이면 내 안을 바꾸고(같은 요청, 기한은 다시 셈), 상대 안에 답하면 역제안이다. 상대가 동의할 때까지 지금 합의가 쓰인다(03 1-2). 기존 항목에는 0원 금액안을
   * 낼 수 있다. 수리 건에서 온 항목이면 {@code SOURCE_IS_REPAIR}다. 나머지 오류는 {@link #addItem}·{@link
   * #proposeExclude}와 같다.
   *
   * @return 만든 제안 ID
   */
  public SettlementCreated proposeItemChange(
      UUID itemId, UUID memberId, String idempotencyKey, ItemProposalRequest request) {
    if (request == null || request.amount() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    SettlementItem item =
        items.findById(itemId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    UUID roomRecordId = item.getRoomRecordId();
    // 남의 호실이면 출처를 알려 주지 않고 NOT_FOUND(ROOM-2a). 출처는 바뀌지 않는 칸이라 잠그기 전에 봐도 된다.
    // 호실 단위 거절(SETTLED 등)은 pipeline이 잠근 뒤에 다시 본다
    gates.read(roomRecordId, Actor.member(memberId));
    if (item.getSource() == SettlementItemSource.REPAIR) {
      throw new BusinessException(ErrorCode.SOURCE_IS_REPAIR);
    }
    ProposalResult result =
        proposals.propose(
            roomRecordId,
            memberId,
            idempotencyKey,
            new AgendaRef(AgendaKind.SETTLEMENT_ITEM, itemId),
            new ProposalCommand(
                List.of(new MoneyLine(request.direction(), null, request.amount())),
                false,
                false,
                request.reason(),
                request.seenProposalId(),
                request.disputeReason()));
    return new SettlementCreated(result.proposalId(), result.replayed());
  }

  private UUID itemRoomOf(UUID itemId) {
    return items
        .findRoomRecordIdById(itemId)
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
  }

  /**
   * 정산 열기(06 4-8, SET-1). 당사자 누구든 거주 중·거주 종료에 연다(03 I). 당사자가 아니면 {@code NOT_FOUND}, 정산 완료면 {@code
   * SETTLED}, 공유를 그만둔 사람이면 {@code SHARING_STOPPED}(pipeline), 이미 열렸으면 {@code SETTLEMENT_EXISTS}다.
   */
  public SettlementCreated open(UUID roomRecordId, UUID memberId, String idempotencyKey) {
    PipelineResult<?> result =
        pipeline.create(
            new ActionCommand(
                roomRecordId,
                Actor.member(memberId),
                ActionType.OPEN_SETTLEMENT,
                idempotencyKey,
                null,
                null,
                null,
                null,
                Map.of()),
            store.opening(),
            rules);
    return new SettlementCreated(result.action().target().id(), result.action().replayed());
  }

  /**
   * 송금 기록(06 4-8 {@code transfers}, SET-4a·4b). 금액·날짜·방향이 없거나 금액이 1보다 작으면 {@code
   * VALIDATION_FAILED}(pipeline 전). 없는 정산·당사자가 아니면 {@code NOT_FOUND}, 정산 완료면 {@code SETTLED}, 공유를
   * 그만둔 사람이면 {@code SHARING_STOPPED}(pipeline)다. 보내는 측이 남기면 보낸 기록, 받는 측이 남기면 [받았어요(혼자)]다.
   */
  public SettlementCreated recordTransfer(
      UUID settlementId, UUID memberId, String idempotencyKey, TransferRequest request) {
    if (request == null
        || request.direction() == null
        || request.amount() == null
        || request.amount() < 1
        || request.paidOn() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    UUID roomRecordId = roomOf(settlementId);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(TransferStateStore.SETTLEMENT_ID, settlementId.toString());
    payload.put(TransferStateStore.DIRECTION, request.direction().name());
    if (request.sameAsTransferId() != null) {
      payload.put(TransferStateStore.SAME_AS, request.sameAsTransferId().toString());
    }
    PipelineResult<?> result =
        pipeline.create(
            new ActionCommand(
                roomRecordId,
                Actor.member(memberId),
                ActionType.RECORD_TRANSFER,
                idempotencyKey,
                null,
                null,
                null,
                null,
                payload),
            transferStore.recording(request.amount(), request.paidOn()),
            transferRules);
    return new SettlementCreated(result.action().target().id(), result.action().replayed());
  }

  /**
   * 송금 응답(06 4-8 {@code respond}, SET-4). 답이 없으면 {@code VALIDATION_FAILED}, 사유에 주민등록번호 형태가 있으면
   * {@code RESIDENT_ID_BLOCKED}(pipeline 전, 03 6-1). 없는 송금·당사자가 아니면 {@code NOT_FOUND}, 그 뒤는 {@code
   * AnswerSupport.answer} 순서다. 내용 지문은 본 판이다.
   */
  public AnswerResult respondTransfer(
      UUID transferId, UUID memberId, String idempotencyKey, RespondRequest request) {
    if (request == null || request.answer() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    ResidentIdGuard.check(request.reason());
    UUID roomRecordId =
        transfers
            .findRoomRecordIdById(transferId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    String reason =
        request.reason() == null || request.reason().isBlank() ? null : request.reason();
    PipelineResult<TransferState> result =
        pipeline.execute(
            new ActionCommand(
                roomRecordId,
                Actor.member(memberId),
                ActionType.RESPOND_TRANSFER,
                idempotencyKey,
                ActionTarget.of(TargetKind.SETTLEMENT_TRANSFER, transferId),
                request.seenVersionNo(),
                transferStore.seenContent(transferId, request.seenVersionNo()).orElse(null),
                reason,
                Map.of("answer", request.answer().name())),
            transferStore.responding(),
            transferRules);
    return new AnswerResult(
        transferId, request.seenVersionNo(), result.state().response(), result.action().replayed());
  }

  /**
   * 정산 끝내기 제안(06 4-8 {@code finish}, SET-5a). 거주 종료 뒤에만, 연결한 상대에게만, 열린 끝내기 요청이 없을 때만({@code
   * INVALID_STATE}). 어느 쪽이든 공유를 그만둔 동안은 {@code SHARING_STOPPED}, [아직 안 끝났어요] 뒤 7일 안이면 {@code
   * ASKED_RECENTLY}다.
   */
  public FinishResult proposeFinish(UUID settlementId, UUID memberId, String idempotencyKey) {
    return finish(
        settlementId,
        memberId,
        idempotencyKey,
        ActionType.PROPOSE_FINISH,
        null,
        null,
        store.proposing());
  }

  /**
   * 정산 끝내기 확인(06 4-8 {@code finish/confirm}, SET-5a·5e). 본 정산 모습 번호가 지금과 다르면 {@code
   * VERSION_CONFLICT}, 요청한 측이면 {@code NOT_COUNTERPART_SIDE}, 열린 요청이 없으면 {@code INVALID_STATE}다.
   * 확인되면 정산 완료다.
   */
  public FinishResult confirmFinish(
      UUID settlementId, UUID memberId, String idempotencyKey, FinishConfirmRequest request) {
    Integer seen = request == null ? null : request.seenVersionNo();
    if (seen == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    return finish(
        settlementId,
        memberId,
        idempotencyKey,
        ActionType.CONFIRM_FINISH,
        seen,
        null,
        store.confirming());
  }

  /**
   * [아직 안 끝났어요](06 4-8 {@code finish/not-yet}, SET-5c). 사유가 비었으면 {@code REASON_REQUIRED}, 주민등록번호
   * 형태면 {@code RESIDENT_ID_BLOCKED}다. 끝내기 요청이 닫히고 요청한 쪽에 혼자 끝내기가 열리지 않는다.
   */
  public FinishResult notYetFinish(
      UUID settlementId, UUID memberId, String idempotencyKey, ReasonRequest request) {
    String reason = request == null ? null : request.reason();
    ResidentIdGuard.check(reason);
    return finish(
        settlementId,
        memberId,
        idempotencyKey,
        ActionType.NOT_YET_FINISH,
        null,
        reason == null || reason.isBlank() ? null : reason,
        store.notYet());
  }

  /**
   * 혼자 끝내기(06 4-8 {@code finish/alone}, SET-5d). 혼자 진행 이유가 없으면 {@code SOLO_NOT_ALLOWED}, 공유를 그만둔
   * 동안은 {@code SHARING_STOPPED}다. 정산 완료가 된다.
   */
  public FinishResult finishAlone(UUID settlementId, UUID memberId, String idempotencyKey) {
    return finish(
        settlementId, memberId, idempotencyKey, ActionType.FINISH_ALONE, null, null, store.alone());
  }

  private FinishResult finish(
      UUID settlementId,
      UUID memberId,
      String idempotencyKey,
      ActionType type,
      Integer seenVersionNo,
      String reason,
      StateStore<SettlementState> stateStore) {
    UUID roomRecordId = roomOf(settlementId);
    PipelineResult<SettlementState> result =
        pipeline.execute(
            new ActionCommand(
                roomRecordId,
                Actor.member(memberId),
                type,
                idempotencyKey,
                ActionTarget.settlement(settlementId),
                seenVersionNo,
                null,
                reason,
                Map.of()),
            stateStore,
            rules);
    SettlementState state = result.state();
    return new FinishResult(
        settlementId, state.settled(), state.finishRequestedBy(), result.action().replayed());
  }

  /**
   * 보증금 금액 적기(06 4-8 {@code deposit-proposals}, SET-1). 안은 돈 안건 장치의 보증금 안건이고({@code settlement →
   * proposal}), 상대는 그 안에 [맞아요]({@code POST /api/proposals/{id}/agree}) 또는 [아니에요 · 다른 금액]({@code
   * dispute} 뒤 다시 적기)으로 답한다. 금액이 없거나 1보다 작으면 {@code VALIDATION_FAILED}(pipeline 전), 없는 정산·당사자가 아니면
   * {@code NOT_FOUND}, 상대가 적은 금액이 답을 기다리면 {@code INVALID_STATE}, 본 안({@code seenProposalId})이 지금
   * 기다리는 안과 다르면 {@code NOT_CURRENT_PROPOSAL}, 정산 완료면 {@code SETTLED}다. 내가 적은 금액이 답을 기다리면 [바꾸기]로 그
   * 안을 바꾼다(같은 요청, MONEY-3f와 같음). 합의 뒤 다시 적으면 바꾸자는 안이고 합의는 상대가 동의할 때까지 그대로다(03 1-2).
   */
  public SettlementCreated proposeDeposit(
      UUID settlementId, UUID memberId, String idempotencyKey, DepositRequest request) {
    if (request == null || request.amount() == null || request.amount() < 1) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    UUID roomRecordId = roomOf(settlementId);
    ProposalResult result =
        proposals.propose(
            roomRecordId,
            memberId,
            idempotencyKey,
            new AgendaRef(AgendaKind.DEPOSIT, settlementId),
            new ProposalCommand(
                List.of(new MoneyLine(LineKind.DEPOSIT, null, request.amount())),
                false,
                false,
                null,
                request.seenProposalId()));
    return new SettlementCreated(result.proposalId(), result.replayed());
  }

  private UUID roomOf(UUID settlementId) {
    return settlements
        .findRoomRecordIdById(settlementId)
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
  }

  /**
   * 다른 행동과 같은 요청에서 정산을 여는 단계(퇴거 점검 시작, 03 H·I, #320). 이미 정산이 있으면 기록 없이 건너뛴다({@code when}, 09 3-1
   * {@code ActionStep}). 같은 트랜잭션이라 앞 단계가 거절되면 정산도 열리지 않는다.
   */
  public ActionStep<SettlementState> openStep() {
    return ActionStep.creating(ActionType.OPEN_SETTLEMENT, store.opening(), rules)
        .when(now -> !now.opened());
  }

  /**
   * 자동 마감 단계(KEEP-2a, 03 A "(자동) 정산 자동 마감", #537). 예약 작업이 {@code Actor.server()}로 이 단계를 pipeline에
   * 넘긴다. 서버 행동이라 공유 중단 중에도 마감되고, 그사이 정산이 끝났으면 행동 없이 {@code SettlementStateStore.AutocloseSkipped}로
   * 건너뛴다(작업자는 "이미 끝남"으로 받음, #499와 같은 방식). 정산 완료 경로는 끝내기 확인과 같다(삭제 기한 저장, 남은 응답 요청은 {@code SETTLED}로
   * 닫힘, 확인 대기·이견 항목은 그대로).
   *
   * <p>호실은 {@code ActionBatch}가 정한다. 정산을 연 적 없는 호실도 이 단계 하나로 마감한다: 잠근 뒤 정산을 만들어 바로 완료하고, 행동은 {@code
   * AUTOCLOSE} 하나만 남는다({@code OPEN_SETTLEMENT} 없음, 대상은 그 정산, #537 C 답 (가)). 그래서 정산 유무와 관계없이 늘 같은
   * 단계다.
   *
   * <p>대상(정산)은 묻지 않고 {@code save}가 정해 돌려주므로 {@code creating}으로 연다. 정산이 이미 있는 호실에서도 그 정산을 "만든 기록"
   * 자리로 돌려준다(호실마다 정산 하나라 같은 키 재실행 비교는 종류만 봐도 맞음). 같은 키로 다시 돈 작업자가 재생 결과 대신 {@code
   * AutocloseSkipped}를 받는 것은 이 단계를 혼자 넘길 때다(재생 때 상태를 다시 읽는 것은 단계 하나짜리 요청뿐).
   */
  public ActionStep<SettlementState> autocloseStep() {
    return ActionStep.creating(ActionType.AUTOCLOSE, store.autoclosing(), rules);
  }
}
