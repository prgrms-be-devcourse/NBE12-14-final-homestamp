package com.chilsuitjo.back.proposal.service;

import com.chilsuitjo.back.action.dto.ActionStep;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.proposal.dto.AgendaHead;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.ProposalBrief;
import com.chilsuitjo.back.proposal.dto.ProposalCommand;
import com.chilsuitjo.back.proposal.dto.ProposalResult;
import com.chilsuitjo.back.proposal.dto.ProposalView;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.rule.ProposalState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * 돈 안건 장치의 입구(03 G-1 "백엔드: 돈 안건"). 제안·동의·이견·다른 안·거둠을 수리비 부담·정산 항목·보증금이 같이 쓴다. 안건마다 다른 것은 head가 어디에
 * 있나뿐이고, head는 {@link AgendaHeadStore}로만 읽고 옮긴다(decisions 2026-11-24).
 *
 * <p>부르는 쪽: repair({@code repair → proposal}), settlement({@code settlement → proposal}). 09 3장 방향
 * 표.
 */
public interface ProposalService {

  /**
   * 제안 또는 역제안을 낸다({@code PROPOSE}·{@code COUNTER}, 06 MONEY-3·4). {@code POST
   * /api/repair-cases/{id}/proposals}는 {@code RepairController}가 받아 이 호실의 수리 건인지 확인한 뒤
   * 부른다(decisions 2026-11-17).
   *
   * <p>{@code ActionPipeline}을 지나므로 부르는 쪽은 {@code @Transactional}을 두지 않는다. 회원의 측은 pipeline이 잠금 뒤에
   * 정하므로 넘기지 않는다(09 3-1 "계약"). 같은 {@code idempotencyKey}로 다시 오면 처음 결과를 {@link
   * ProposalResult#replayed()} {@code true}로 돌려준다(06 4-0).
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param memberId 제안하는 회원 ID
   * @param idempotencyKey 요청의 {@code Idempotency-Key}
   * @param agenda 제안할 안건
   *     <p>화면이 본 기다리는 안({@link ProposalCommand#seenProposalId()})이 잠근 뒤 지금 기다리는 안과 같아야
   *     받는다(decisions 2026-11-29). 기다리는 안이 없으면 새 제안이다: 미정·이견이면 합의 대기, 합의됨·비용 없음이면 합의는 그대로이고 새 안은
   *     바꾸자는 안이다(MONEY-3d). 기다리는 안이 내 안이면 [바꾸기]다: 새 제안 행({@code replaces_id} = 이전 안, 회차 그대로)이 기다리는
   *     안이 되고 상태·합의는 그대로이며 응답 요청은 같은 요청에 묶인다(MONEY-3f). 수리비·정산 항목에서 상대의 안이 기다리면 이견 사유와 함께 역제안한다. 기존
   *     합의를 유지하고, 지난 요청을 답함으로 닫은 뒤 역제안의 응답 요청을 연다(MONEY-4a).
   * @param cmd 금액 줄·비용 없음·사유·본 안·역제안의 이견 사유
   * @return 만든 제안 ID와 재요청 여부. {@link ProposalResult#agenda()}는 {@code null}이다(만드는 행동의 응답은 만든 ID만,
   *     06 4-0)
   * @throws com.chilsuitjo.back.global.error.BusinessException 줄 모양이 안건에 맞지 않으면 {@code
   *     VALIDATION_FAILED}, 제3자 설명이나 이견 사유가 주민등록번호 형태면 {@code RESIDENT_ID_BLOCKED}, 본 안이 지금 기다리는 안과
   *     다르면 {@code NOT_CURRENT_PROPOSAL}, 역제안에 이견 사유가 빠지면 {@code REASON_REQUIRED}, 역제안할 수 없는 안이면
   *     {@code INVALID_STATE}, 줄 금액의 합이 전체 금액과 다르면 {@code SUM_MISMATCH}, 다른 호실의 대상이면 {@code
   *     NOT_FOUND}, 호실 단위 거절은 pipeline의 오류({@code SETTLED} 등)
   */
  ProposalResult propose(
      UUID roomRecordId,
      UUID memberId,
      String idempotencyKey,
      AgendaRef agenda,
      ProposalCommand cmd);

  /**
   * 바탕 금액이 같이 확인돼 바뀌었을 때 합이 맞지 않는 안을 내린다(03 E "(자동) 지불 합계 변경", 06 MONEY-3b·3e). 행동으로 남기지 않고 원인
   * 행동({@code RESPOND_AMOUNT} 등)에 딸린 일이다(decisions 2026-11-17). 그래서 멱등 키를 받지 않고, 원인 행동이 호실을 잠근 트랜잭션
   * 안에서만 부른다(트랜잭션이 없으면 Spring이 거절한다).
   *
   * <p>부르는 곳: repair가 {@code PaymentAmountConfirmed}를 듣고 부른다({@code
   * PaymentAmountConfirmedListener}, decisions 2026-11-16). 비교할 금액은 받지 않는다: head 저장소가 payment에서 읽은
   * 확인된 합({@code AgendaState.requiredTotal})과 비교한다(decisions 2026-11-24 "값의 출처를 하나로"). 합의한 안의 합이
   * 다르면 합의를 풀고(이전 합의는 참고로 남음), 기다리는 안의 합이 다르면 합의 전후와 상관없이 닫아 그 응답 요청을 {@code CLOSED}({@code
   * AMOUNT_CHANGED})로 닫는다(05 2-4 ④). 비용 없음 안은 확인된 합이 0일 때만 맞는다. 합의도 기다리는 안도 남지 않으면 미정이다(decisions
   * 2026-11-29). 무엇이든 내렸으면 두 사람에게 "전체 금액이 바뀌었어요"를 알려 준다({@code REPAIR_TOTAL_CHANGED}, 응답 요청·문자 없음).
   * 맞지 않는 안이 없으면 아무것도 바꾸지 않고 알리지도 않는다.
   *
   * <p>지금은 수리비 부담({@code REPAIR_BURDEN})만 받는다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 바탕 금액이 바뀐 안건
   */
  void rebase(UUID roomRecordId, AgendaRef agenda);

  /**
   * 수리 건에서 온 정산 항목을 수리 건 금액에 다시 맞추는 안(03 I "(자동) 수리 건 변경", 06 SET-2c). 수리 건 합의가 새로 정해지거나 같이 확인한 금액이
   * 바뀌어 후보가 달라졌을 때 settlement가 부른다. {@link #rebase}처럼 원인 행동에 딸린 일이라 그 트랜잭션 안에서 호실을 잠근 뒤에만 부른다.
   *
   * <p>{@code side}가 낸 새 안이 기다리는 안이 되고 합의는 풀려 확인 대기다(이전 합의는 이력). 기다리던 안이 같은 측의 금액 안이면 그 안을 바꾸는 것이라
   * 같은 요청에 묶이고 문자는 다시 가지 않는다. 그 밖의 기다리던 안은 "금액이 바뀌어 닫힘"이다. 전이는 {@code
   * ProposalTransitions.fromSource}다. 행동 기록은 원인 행동에 딸린 서버 행동 {@code PROPOSE}(대상은 새 안, payload
   * {@code source} {@code REPAIR}·{@code side})이고, 같은 전이로 다시 쌓인다. 같은지 비교는 부르는 쪽이 한다(같으면 부르지 않음).
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 정산 항목 안건({@code SETTLEMENT_ITEM})
   * @param side 새 안을 낸 측으로 남길 측(원인 행동을 한 측)
   * @param cmd 금액 줄 하나(공제·추가) 또는 빼기 안, 사유
   * @return 새 안 ID
   */
  UUID reproposeFromSource(
      UUID roomRecordId, AgendaRef agenda, PartySide side, ProposalCommand cmd);

  /**
   * 수리 건 돈이 다시 정해지지 않았을 때 그 수리 건에서 온 정산 항목의 합의를 풀고 기다리던 안을 닫는다(06 SET-2c). 새 안은 없고 기다리는 안이 없는 확인
   * 대기(금액 미정)다. {@link #rebase}처럼 행동으로 남기지 않고 원인 행동의 트랜잭션 안에서만 부른다. 전이는 {@code
   * ProposalTransitions.releaseForSource}다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 정산 항목 안건({@code SETTLEMENT_ITEM})
   */
  void releaseFromSource(UUID roomRecordId, AgendaRef agenda);

  /**
   * 정산 완료 때 그 호실의 기다리는 안을 모두 비운다(03 3장 G "정산 완료 때 … 기다리던 제안 … 정산 완료로 닫힘", 06 SET-5f). {@link
   * #rebase}처럼 행동으로 남기지 않고 정산 완료 행동에 딸린 일이라, 그 트랜잭션 안에서 호실을 잠근 뒤에만 부른다.
   *
   * <p>안건의 상태와 합의는 그대로 둔다. 합의가 있으면 그 합의가 굳고, 합의 대기였으면 미합의로 남는다(03 1-5 "미합의는 미합의로", #452 리뷰). 기다리던
   * 안의 {@code PROPOSAL} 응답 요청은 부르는 쪽이 같은 트랜잭션에서 {@code SETTLED}로 닫으므로, 그 안은 "정산 완료로 닫힘"으로
   * 보인다({@code ProposalOutcome.CLOSED}). 정산 완료 뒤에는 호실 단위 거절({@code SETTLED})로 새 제안·답이 막힌다.
   *
   * @param roomRecordId 정산이 완료된 호실 기록 ID
   */
  void closeAllInRoom(UUID roomRecordId);

  /**
   * 기다리는 안에 상대 측이 동의한다({@code AGREE}, 06 MONEY-3). {@code POST /api/proposals/{id}/agree}를 {@code
   * ProposalController}가 받아 부른다. 트랜잭션·측·재요청은 {@link #propose}와 같다.
   *
   * <p><b>아직 계약과 다르다</b>: 돌려주는 {@link ProposalResult#agenda()}는 {@code null}이다. 처리 뒤 안건(합의·이력)은 화면이
   * 수리 건 상세를 다시 불러와 본다. 안건 조립은 상세 조회의 돈 칸을 만들 때 채운다.
   *
   * @param proposalId 동의할 제안 ID
   * @param memberId 동의하는 회원 ID
   * @param idempotencyKey 요청의 {@code Idempotency-Key}
   * @return 동의한 제안 ID와 재요청 여부
   * @throws com.chilsuitjo.back.global.error.BusinessException 지금 기다리는 안이 아니면 {@code
   *     NOT_CURRENT_PROPOSAL}, 내 제안이면 {@code OWN_PROPOSAL}, 나눈 금액의 합이 전체 금액과 다르면 {@code
   *     SUM_MISMATCH}, 없는 제안이면 {@code NOT_FOUND}, 호실 단위 거절은 pipeline의 오류
   */
  ProposalResult agree(UUID proposalId, UUID memberId, String idempotencyKey);

  /**
   * 기다리는 안에 상대 측이 이견을 남긴다({@code DISPUTE_PROPOSAL}, 03 E). {@code POST
   * /api/proposals/{id}/dispute}를 {@code ProposalController}가 받아 부른다. 사유는 필수이고 행동 기록의 {@code
   * reason}에 남는다(decisions 2026-11-19). 합의 뒤 바꾸자는 안에 남긴 이견이면 합의는 그대로다(03 1-2). 트랜잭션·측·재요청·돌려주는 값은
   * {@link #agree}와 같다.
   *
   * @param proposalId 이견을 남길 제안 ID
   * @param memberId 이견을 남기는 회원 ID
   * @param idempotencyKey 요청의 {@code Idempotency-Key}
   * @param reason 이견 사유
   * @return 그 제안 ID와 재요청 여부
   * @throws com.chilsuitjo.back.global.error.BusinessException 사유가 없거나 공백뿐이면 {@code
   *     REASON_REQUIRED}, 주민등록번호 형태면 {@code RESIDENT_ID_BLOCKED}, 지금 기다리는 안이 아니면 {@code
   *     NOT_CURRENT_PROPOSAL}, 내 제안이면 {@code OWN_PROPOSAL}, 없는 제안이면 {@code NOT_FOUND}, 호실 단위 거절은
   *     pipeline의 오류
   */
  ProposalResult dispute(UUID proposalId, UUID memberId, String idempotencyKey, String reason);

  /**
   * 낸 쪽이 상대가 답하기 전에 기다리는 안을 거둔다({@code WITHDRAW}, 06 MONEY-3g). {@code POST
   * /api/proposals/{id}/withdraw}를 {@code ProposalController}가 받아 부른다. 안건 상태와 상관없이 받는다(합의 대기, 합의 뒤
   * 바꾸자는 안, 미확인 포함). 기다리는 안을 비우고 응답 요청은 거둠({@code WITHDRAWN})으로 닫으며 문자는 없다. 돈 상태는 합의가 있으면 그대로, 없으면
   * 미정이다(decisions 2026-11-29). 트랜잭션·측·재요청·돌려주는 값은 {@link #agree}와 같다.
   *
   * @param proposalId 거둘 제안 ID
   * @param memberId 거두는 회원 ID
   * @param idempotencyKey 요청의 {@code Idempotency-Key}
   * @return 그 제안 ID와 재요청 여부
   * @throws com.chilsuitjo.back.global.error.BusinessException 지금 기다리는 안이 아니면 {@code
   *     NOT_CURRENT_PROPOSAL}, 상대 측이면 {@code NOT_COUNTERPART_SIDE}, 없는 제안이면 {@code NOT_FOUND}, 호실
   *     단위 거절은 pipeline의 오류
   */
  ProposalResult withdraw(UUID proposalId, UUID memberId, String idempotencyKey);

  /**
   * 공유를 그만둔 뒤 다시 계산할 때, 보이는 지불 [맞아요] 하나 바로 뒤의 기준 금액(03 1-2 "금액"). 수리 건 상세·목록이 payment에서 읽어 넘긴다.
   *
   * @param roomSeq 그 [맞아요] 행동의 호실 행동 번호. 제안 행동과 섞을 순서를 정하는 데만 쓴다
   * @param total 그 뒤의 기준 금액(상대 당사자에게 준 돈 제외)
   */
  record ConfirmedTotal(long roomSeq, long total) {}

  /**
   * 보는 사람에게 보이는 행동만으로 다시 계산한 안건 상태(03 6-6 9번 "상태도 그 시각까지로 다시 계산", 3-1 "사진·돈 포함 모든 줄"). 공유를 그만둔 뒤 수리
   * 건 상세·목록이 같은 값을 보이려고 부른다(06 4-6, decisions 2026-11-27). 다시 쌓는 방법은 {@link #headAsSeen}과 같다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 다시 계산할 안건
   * @param sees 행동을 남긴 측(서버 행동이면 null)과 시각을 받아 보는 사람에게 보이는지
   * @param confirmedTotals 같은 범위({@code sees})로 읽은 보이는 지불 [맞아요] 지점들, 행동 번호 순
   * @return 보이는 행동만으로 계산한 안건 상태. 보이는 제안 행동이 없으면 {@code NONE}
   */
  AgendaStatus statusAsSeen(
      UUID roomRecordId,
      AgendaRef agenda,
      BiPredicate<PartySide, Instant> sees,
      List<ConfirmedTotal> confirmedTotals);

  /**
   * 보는 사람에게 보이는 행동만으로 다시 쌓은 head 전체(상태·기다리는 안·합의한 안·풀린 이전 합의·이견). 이견은 기다리는 안이 없고 보이는 마지막 안건 행동이 이견일
   * 때 그 대상 안·사유·시각이다(이견 상태이거나, 합의 뒤 바꾸자는 안에 이견을 남겨 합의가 그대로일 때). 수리 건 상세의 {@code money}가 상태와 안들을 같은
   * 시점으로 보이려고 부른다(06 4-6).
   *
   * <p>이 안건의 제안 행동(제안·바꾸기·동의·이견·철회)과 보이는 지불 [맞아요] 지점을 행동 번호 순으로 섞어, 제안 행동은 {@code
   * ProposalTransitions}로 쌓고 [맞아요] 지점마다 그 기준 금액으로 {@code ProposalTransitions.rebase}를 부른다. 그래서 바탕
   * 금액이 바뀌어 풀린 합의와 닫힌 기다리던 안도 지금과 같이 내려간다(decisions 2026-11-30, 2026-11-29의 다시 계산 한계를 없앰). 제안 행동의
   * 합계 검사는 행동을 남길 때 이미 통과했으니 다시 보지 않는다.
   *
   * <p>읽기만 한다(잠그지 않음). 지금은 수리비 부담({@code REPAIR_BURDEN})만 받는다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 다시 계산할 안건
   * @param sees 행동을 남긴 측(서버 행동이면 null)과 시각을 받아 보는 사람에게 보이는지
   * @param confirmedTotals 같은 범위({@code sees})로 읽은 보이는 지불 [맞아요] 지점들, 행동 번호 순
   * @return 보이는 행동만으로 계산한 head. 보이는 제안 행동이 없으면 상태 {@code NONE}, 안들은 null
   */
  AgendaHead headAsSeen(
      UUID roomRecordId,
      AgendaRef agenda,
      BiPredicate<PartySide, Instant> sees,
      List<ConfirmedTotal> confirmedTotals);

  /**
   * 지금 head(다시 계산하지 않음)에 보는 사람에게 보이는 행동으로 정한 풀린 이전 합의와 이견을 더한 것. 공유를 그만두지 않았을 때(상대가 탈퇴해 {@code
   * asOf}가 없을 때 포함) 수리 건 상세의 {@code money}가 부른다(06 4-6). 풀린 이전 합의는 지금 합의가 없을 때 보이는 마지막 동의의 안이다: 합의는
   * 바탕 금액이 바뀔 때만 풀리기 때문이다(03 1-2 "합의가 풀리는 유일한 경우"). 이견은 {@link #headAsSeen}과 같은 기준이다.
   *
   * <p>읽기만 한다(잠그지 않음). 지금은 수리비 부담({@code REPAIR_BURDEN})만 받는다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 안건
   * @param sees 행동을 남긴 측(서버 행동이면 null)과 시각을 받아 보는 사람에게 보이는지
   * @return 지금 head와 풀린 이전 합의·이견
   */
  AgendaHead currentHead(UUID roomRecordId, AgendaRef agenda, BiPredicate<PartySide, Instant> sees);

  /**
   * 이 측이 지금 이 안건에 할 수 있는 돈 안건 행동(제안·동의·이견·철회). 실제 요청과 같은 규칙({@code ProposalTransitions.available})을
   * 지금 head와 기다리는 안, 기준 금액으로 본다(06 4-0 "버튼은 실제 요청과 같은 판단", decisions 2026-11-24). 호실 단위 거절({@code
   * RoomGate.rejection})과 제안의 줄·이견 사유는 보지 않는다(부르는 쪽·실제 요청이 봄). 잠그지 않고 읽기만 하며 부르는 쪽의 읽기 트랜잭션 안에서 돈다.
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 안건
   * @param side 보는 측
   * @return 할 수 있는 행동. 보는 측이 없으면 빈 목록
   */
  List<ActionType> availableActions(UUID roomRecordId, AgendaRef agenda, PartySide side);

  /**
   * 안건 하나의 제안 모두를 줄까지, 낸 순서대로(바꾸기 포함). 읽기만 한다. 수리 건 상세가 head가 가리키는 안과 마지막 안을 줄까지 보일 때 부른다(06 4-6
   * {@code money}). 보이는 범위는 거르지 않는다(부르는 쪽이 거름).
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 안건
   * @return 제안 목록. 제안이 없거나 다른 호실의 안건이면 비어 있다
   */
  List<ProposalView> views(UUID roomRecordId, AgendaRef agenda);

  /**
   * 제안 하나의 요약(낸 측·금액 합·시각). 읽기만 한다. 안건 주인이 head가 가리키는 기다리는 안·합의한 안을 화면에 보일 때 부른다(정산의 보증금, SET-1).
   *
   * @param roomRecordId 제안이 속한 호실 기록 ID
   * @param proposalId 제안 ID
   * @return 요약. 없는 제안이거나 다른 호실의 제안이면 비어 있다
   */
  Optional<ProposalBrief> brief(UUID roomRecordId, UUID proposalId);

  /**
   * 안건 하나의 제안 요약 모두, 낸 순서대로(바꾸기·빼기 안 포함). 읽기만 한다. head가 아무 안도 가리키지 않을 때(이견 뒤, 정산 완료로 닫힌 뒤) 안건 주인이
   * 마지막 안을 화면에 보일 때 부른다(정산 항목, SET-2).
   *
   * @param roomRecordId 안건이 속한 호실 기록 ID
   * @param agenda 안건
   * @return 요약 목록. 제안이 없거나 다른 호실의 안건이면 비어 있다
   */
  List<ProposalBrief> briefs(UUID roomRecordId, AgendaRef agenda);

  /**
   * 같은 요청의 앞 단계가 만든 안건에 첫 제안을 내는 단계({@code PROPOSE}). 정산 항목 넣기처럼 안건 행과 첫 제안을 한 요청·한 트랜잭션으로 남길 때
   * 쓴다(06 SET-2). 모양은 부를 때 {@link #propose}와 같이 본다({@code VALIDATION_FAILED}·{@code
   * REASON_REQUIRED} 등, pipeline 전).
   *
   * @param kind 안건 종류
   * @param targetId 앞 단계가 만든 안건 대상 ID. 이 단계가 처음 읽을 때 한 번 부른다
   * @param cmd 금액 줄·빼기·사유
   * @return {@code ActionBatch}에 넣을 단계
   */
  ActionStep<ProposalState> proposeStep(
      AgendaKind kind, Supplier<UUID> targetId, ProposalCommand cmd);
}
