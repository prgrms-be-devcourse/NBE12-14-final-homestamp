package com.chilsuitjo.back.repair.dto;

import com.chilsuitjo.back.action.dto.SupplementView;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.payment.rule.ConfirmStrength;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.repair.rule.CauseBasis;
import com.chilsuitjo.back.repair.rule.ClosedBy;
import com.chilsuitjo.back.repair.rule.MoneyStatus;
import com.chilsuitjo.back.repair.rule.RepairStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 수리 건 상세({@code GET /api/repair-cases/{id}}, 06 4-6·S-12).
 *
 * <p>영역마다 칸을 나눠 둔다. 지금은 기본 정보·내용·하자 인정·부담 상태·수리 건 사진만 있고, 원인 설명·진행 상황·경과·통지 상태는 그 기능을 만드는 PR에서 칸을
 * 더한다(이미 있는 칸은 바꾸지 않는다, #164).
 *
 * @param id 수리 건
 * @param roomRecordId 호실 기록
 * @param mySide 보는 사람의 측
 * @param registeredBy 등록한 측. 하자에 답하는 쪽은 그 반대 측이다
 * @param status 수리 진행(시작 전 → 처리 중 → 종료 확인 대기 → 처리 완료)
 * @param closeRequestedBy 종료 확인 대기면 종료를 요청한 측(화면의 "○○ 쪽이 종료를 요청했어요"). 종료 확인 대기가 아니면 null
 * @param closedBy 처리 완료면 누가 확인해 끝났나(양측 / 한쪽: 화면의 "처리 완료(○○ 확인)"). 처리 완료가 아니면 null
 * @param closeObjection 혼자 끝낸 처리 완료에 상대가 남긴 이견(06 REP-5f "○○ 님 이견(날짜, 사유)"). 상태는 바꾸지 않는다. 혼자 끝낸 처리
 *     완료가 아니거나(양측 확인이 되면 이견은 이력) 이견이 없으면 null
 * @param solo 혼자 진행 가능으로 바뀐 수리 건인지(ROOM-7)
 * @param createdAt 등록한 시각
 * @param asOf 공유를 그만둬 보이는 범위를 고정한 시각(화면의 "○월 ○일 기준", 03 6-6 9번). 이때 {@code status}·{@code
 *     content}·{@code defect}·{@code money}는 그 시각까지의 행동과 보는 사람 자신의 행동으로 다시 계산한 값이다. 고정되지 않았으면 null.
 *     상대가 탈퇴했으면 남은 공유 중단 시각이 있어도 null이고 상태는 지금 값이다(06 CONS-3p, 호실 상세와 같음). 이때는 중단 동안 탈퇴자가 남긴 내용(원인
 *     설명·진행 상황·고친 내용·사진)만 가린다(03 6-4, {@code RepairSight})
 * @param content 보이는 판(고정되지 않았으면 지금 판)
 * @param defect 하자 인정
 * @param money 돈(부담 상태·지불·부담 안, {@link Money})
 * @param photos 수리 건에 붙은 사진(하자 등록·보충, {@code sortOrder} 순). 보는 사람이 볼 수 있는 것만이고 지운 사진은 흔적({@code
 *     erased})으로 남는다(03 3-1, 불변식 16). 주소는 {@code POST /api/photos/view-urls}로 따로 받는다
 * @param causeNotes 원인 설명(06 REP-8). 측마다 지금 설명 하나이고 고치기 전 설명은 {@code previous}에 접혀 있다. 공유를 그만둔 뒤에는
 *     {@code asOf}까지의 설명·응답과 보는 사람 자신의 것만 보인다(03 6-6 9번)
 * @param progressNotes 진행 상황(06 REP-6, 남긴 순서). 공유를 그만둔 뒤에는 그 시각까지 남긴 것과 보는 사람 자신의 것만 보인다(03 6-6 9번)
 * @param closeRequest 종료 확인 요청 중 가장 최근 것(06 4-6, REP-5, #339). 요청이 없었으면 null. 공유를 그만둔 뒤에는 그 시각 뒤에
 *     상대가 연 요청이면 null이다({@code RepairSight}와 같은 기준)
 * @param corrections 내용(부위·제목·설명)의 고친 내용(06 REP-7, 만든 순서). 기다림·보류·이견은 앞모습 아래 상자에, 확인됨·거둠·대신됨·닫힘은
 *     [고친 이력 ▸]에 그린다(03 G "화면 규칙 네 줄"). 공유를 그만둔 뒤에는 {@code asOf}까지 고친 것과 보는 사람 자신이 고친 것만 보이고, 그 뒤
 *     상대의 응답은 드러나지 않는다(03 6-6 9번)
 * @param availableActions 지금 이 사람이 누를 수 있는 행동. 이름은 API 끝 단어와 같다(06 4-0 "할 수 있는 행동"). 원인 설명 응답은 설명마다
 *     {@code CauseNote.canRespond}로, 고친 내용 응답·거두기는 고친 내용마다 {@code Correction.availableActions}로 준다.
 *     [모두 확인]은 {@code accept-all}
 */
public record RepairCaseDetail(
    UUID id,
    UUID roomRecordId,
    PartySide mySide,
    PartySide registeredBy,
    RepairStatus status,
    PartySide closeRequestedBy,
    ClosedBy closedBy,
    CloseObjection closeObjection,
    boolean solo,
    Instant createdAt,
    UUID previousCaseId,
    Instant asOf,
    Content content,
    Defect defect,
    Money money,
    List<PhotoCard> photos,
    List<CauseNote> causeNotes,
    List<ProgressNote> progressNotes,
    CloseRequest closeRequest,
    List<Correction> corrections,
    List<String> availableActions) {

  /**
   * 종료 확인 요청(06 4-6 {@code closeRequest}). 화면의 "종료 요청됨 · ○○ 님 확인 없음(날짜부터) · 이유"의 날짜는 미확인이 된 기한
   * {@code dueAt}, 이유는 {@code soloReason}이고, 답 없이 닫혔으면 {@code closedReason}이다(03 4장 "'확인 없음' 화면
   * 표시").
   *
   * @param status {@code WAITING}·{@code ANSWERED}·{@code UNCONFIRMED}·{@code WITHDRAWN}·{@code
   *     CLOSED}
   * @param openedAt 처음 연 시각
   * @param dueAt 미확인이 되는 기한. 아직 정해지지 않았으면 null(NOTI-4b)
   * @param soloReason 혼자 진행이 열린 이유. 없으면 null
   * @param closedReason 답 없이 닫혔으면 그 이유, 아니면 null
   * @param closedAt 닫힌 시각, 닫히지 않았으면 null
   */
  public record CloseRequest(
      RequestStatus status,
      Instant openedAt,
      Instant dueAt,
      SoloReason soloReason,
      ClosedReason closedReason,
      Instant closedAt) {}

  /**
   * 고친 내용 하나(03 G). 상대 화면은 앞모습({@code content})과 새 값을 비교해 바뀐 글자만 표시한다(REP-7f).
   *
   * @param field 칸({@code roomPartId}·{@code title}·{@code description})
   * @param newValue 새 값. 부위면 부위 ID, 설명을 비우면 null
   * @param newPartName 부위를 고쳤으면 새 부위 이름. 그 밖에는 null
   * @param requestedBy 고친 측
   * @param reason 고친 이유
   * @param status 기다림 / 확인됨 / 거절(보류·이견) / 미확인 / 거둠 / 대신됨 / 닫힘
   * @param answer 상대의 지금 응답(확인 전이면 {@code PENDING}, 거절이면 {@code NEED_MORE}·{@code DISPUTE})
   * @param answerReason 보류·이견의 사유. 그 밖에는 null
   * @param answeredAt 마지막 응답 시각. 없으면 null
   * @param closedReason 닫혔으면 이유(예: {@code CLOSED_BY_BOTH} "처리 완료로 닫힘")
   * @param photos 다시 보낼 때 더한 근거 사진(대상 {@code CORRECTION_REQUEST}, 단계 {@code BEFORE}). 처음 고친 내용이면 빈
   *     목록
   * @param availableActions 이 고친 내용에 지금 누를 수 있는 행동({@code respond}·{@code withdraw}·{@code
   *     resubmit})
   */
  public record Correction(
      UUID id,
      String field,
      Object newValue,
      String newPartName,
      PartySide requestedBy,
      String reason,
      CorrectionStatus status,
      AckState answer,
      String answerReason,
      Instant answeredAt,
      ClosedReason closedReason,
      Instant createdAt,
      List<PhotoCard> photos,
      List<String> availableActions) {}

  /**
   * 진행 상황 하나(06 REP-6). 상태는 바꾸지 않는 기록이라 고칠 수 없다(판이 하나).
   *
   * @param side 남긴 측
   * @param text 글. 사진만 남겼으면 빈 글자
   * @param asksCheck [상황이 바뀌었어요]를 켜서 상대에게 확인을 요청했는지(REP-6d)
   * @param photos 진행 상황 사진(단계 {@code PROGRESS})
   * @param response 상대의 지금 답. [상황이 바뀌었어요]가 아니거나 아직 답이 없으면 null
   * @param canRespond 보는 사람이 답할 수 있는지(상황 변화 확인 요청이고 상대 측이며 맞아요가 아님, {@code POST
   *     /api/progress-notes/{id}/respond})
   */
  public record ProgressNote(
      UUID id,
      PartySide side,
      String text,
      boolean asksCheck,
      Instant createdAt,
      List<PhotoCard> photos,
      ProgressResponse response,
      boolean canRespond) {}

  /**
   * [상황이 바뀌었어요]로 남긴 진행 상황에 상대가 한 지금 답(06 REP-6d). 보는 사람에게 보이는 응답 중 마지막 것이다.
   *
   * @param answer 맞아요 / 보류 / 이견
   * @param reason 보류·이견의 사유. 맞아요면 null
   * @param at 답한 시각
   */
  public record ProgressResponse(AckState answer, String reason, Instant at) {}

  /**
   * 원인 설명 하나(03 D-2 "원인에 대한 설명"). 화면은 "세입자의 설명 · 근거: 내 추측"처럼 보이고 "원인 확인됨"·"책임 있음"은 쓰지 않는다.
   *
   * @param side 남긴 측
   * @param basis 근거 종류(내 추측 / 직접 봤어요 / 업체·전문가 소견 / 다른 사람에게 들었어요)
   * @param expertName 업체·전문가 이름. 없으면 null
   * @param previousId 이 설명이 고친 이전 설명. 처음 설명이면 null. 고치려면 지금 설명의 {@code id}를 {@code previousId}로 보낸다
   * @param response 상대 응답. 아직 없으면 null("○○ 응답 전")
   * @param photos 근거 사진(단계 {@code BASIS})
   * @param canRespond 보는 사람이 이 설명에 응답할 수 있는지(지금 설명이고 상대 측이며 맞아요가 아님)
   * @param previous 고치기 전 설명들(새것부터). 지금 설명에만 있고 이전 설명에서는 빈 목록이다
   */
  public record CauseNote(
      UUID id,
      PartySide side,
      String text,
      CauseBasis basis,
      String expertName,
      UUID previousId,
      Instant createdAt,
      CauseResponse response,
      List<PhotoCard> photos,
      boolean canRespond,
      List<CauseNote> previous) {}

  /**
   * 원인 설명에 대한 응답. 그 설명에만 붙고 고친 새 설명에는 붙지 않는다(REP-8c).
   *
   * @param answer 맞아요 / 보류 / 이견
   * @param reason 보류·이견의 사유. 맞아요면 null
   */
  public record CauseResponse(AckState answer, String reason, Instant at) {}

  /**
   * 혼자 끝낸 건에 남은 이견(마지막 [아직 안 됐어요], 행동 기록 {@code NOT_YET}이 원본).
   *
   * @param side 이견을 남긴 측(혼자 끝낸 측의 상대)
   * @param reason 사유
   * @param at 남긴 시각
   */
  public record CloseObjection(PartySide side, String reason, Instant at) {}

  /**
   * 지금 판({@code repair_content}).
   *
   * @param no 판 번호. 하자에 답할 때 {@code seenVersionNo}로 보낸다
   * @param partName 부위 이름(지금 이름. 판에는 부위 ID만 남는다)
   * @param description 설명. 없으면 null
   */
  public record Content(
      int no, UUID roomPartId, String partName, String title, String description) {}

  /**
   * 하자 인정.
   *
   * @param ack 확인 기다림 / 맞아요 / 보류 / 이견 / 확인 없음
   * @param nextRerequestAt 다음에 보충할 수 있는 시각("○월 ○일부터 다시 요청할 수 있어요"). 보충한 적이 없으면 null
   * @param ackAt 같이 확인한 시각(하자에 맞아요가 남은 시각). 아직이면 null. 사진 {@code createdAt}이 이보다 뒤면 화면이 "확인 뒤 추가"로
   *     보인다(06 REP-7g)
   * @param supplements 하자에 남은 보충(남긴 순서). 보이는 범위는 그 보충 행동({@code SUPPLEMENT})과 같다(#728). 없으면 빈 목록
   * @param soloReason {@code ack}가 {@code UNCONFIRMED}일 때만: 하자 확인 요청이 미확인이 될 때 서버가 정한 혼자 진행 이유(03
   *     4장 "'확인 없음' 화면 표시", #868). 양쪽이 같은 값을 본다. 지금 연결 상태로 다시 정하지 않는다. 그 밖에는 null
   */
  public record Defect(
      AckState ack,
      Instant nextRerequestAt,
      Instant ackAt,
      List<SupplementView> supplements,
      SoloReason soloReason) {}

  /**
   * 돈 영역(06 4-6 {@code money}, S-13, #545). 합의한 안·기다리는 안·마지막 안은 정산 항목(06 4-8 {@code items})과 같은
   * 이름이고, 줄은 부담 제안 요청과 같은 모양({@code lines}·{@code noCost})이다. 공유를 그만둔 뒤({@code asOf})에는 상태·세
   * 안·지불·응답이 모두 그 시각까지의 행동과 보는 사람 자신의 행동으로 다시 계산한 값이다. 버튼은 실제 요청과 같은 판단으로 지금 상태로 계산한다.
   *
   * @param status 미정 / 확인 기다림 / 합의 / 이견 / 비용 없음
   * @param confirmedTotal 같이 확인된 지불 합(보이는 지불 기준, 받는 사람이 상대 당사자인 지불은 뺌). 부담 제안 줄의 합이 이 값과 같아야
   *     한다(MONEY-3a). 0이면 비용 없음만 받고, 0이 아니면 비용 없음은 받지 않는다(#508)
   * @param pendingTotal 확인 중인 지불 합(03 1-2 "확인 중 +○원 · 확인되면 나누기에 들어가요"). 보이는 응답이 확인 전인 지불의 지금 판 금액이고
   *     받는 사람이 상대 당사자인 지불은 뺀다. 보류·이견은 넣지 않는다
   * @param payments 지불(기록 순서)
   * @param agreed 지금 합의한 안. 없으면 null
   * @param previousAgreed 바탕 금액이 바뀌어 풀린 이전 합의(03 1-2 "전체 금액이 바뀌었어요"와 함께 참고로). 지금 합의가 있으면 null
   * @param waiting 답 기다리는 안. 합의 뒤 바꾸자는 안이면 {@code agreed}와 함께 온다. 없으면 null
   * @param last 합의도 기다리는 안도 없을 때(이견·거둠·금액이 바뀌어 닫힌 뒤) 보이는 마지막 안. 그 밖에는 null
   * @param dispute 지금 화면에 해당하는 이견(이견 상태, 또는 합의 뒤 바꾸자는 안에 이견을 남겨 합의가 그대로일 때). 없으면 null
   * @param availableActions {@code payments}(지불 기록), {@code proposals}(부담 제안: 기다리는 안이 없거나 내 안일 때, 내
   *     안이면 [바꾸기])
   */
  public record Money(
      MoneyStatus status,
      long confirmedTotal,
      long pendingTotal,
      List<Payment> payments,
      ProposalTerms agreed,
      ProposalTerms previousAgreed,
      ProposalWaiting waiting,
      ProposalTerms last,
      ProposalDispute dispute,
      List<String> availableActions) {}

  /**
   * 지불 하나(06 4-6 {@code money.payments}, MONEY-1·2).
   *
   * @param id 지불 ID
   * @param payer 낸 사람
   * @param payee 받는 사람
   * @param amount 금액(원)
   * @param paidOn 낸 날짜
   * @param evidenceKind 증빙 종류. 없으면 null
   * @param recordedBySide 기록한 측
   * @param versionNo 지금 판 번호(응답의 {@code seenVersionNo})
   * @param response 확인 전 / 맞아요 / 보류 / 이견
   * @param confirmedAmount 맞아요면 같이 확인한 금액, 아니면 null
   * @param confirmStrength 확인 강도(05 2-5): 맞아요면 양측 확인, 아니면 보이는 증빙 사진이 있으면 증빙, 없으면 한쪽 기록
   * @param responseReason 보류·이견 사유(03 F). 응답 전이거나 사유가 없으면 null
   * @param respondedAt 응답을 남긴 시각. 응답 전이면 null
   * @param createdAt 기록한 시각
   * @param stamped 상대가 한 번이라도 금액에 답했는지. true면 [고치기]가 바로 바뀌지 않고 확인 요청이 된다(사유 필요, 03 G). 보충으로 응답이
   *     {@code PENDING}이 돼도 true로 남는다
   * @param nextRerequestAt 다음에 [보충하고 다시 확인 요청]·[사진 더해서 다시 요청]을 할 수 있는 시각("○월 ○일부터 다시 요청할 수 있어요"). 둘
   *     다 한 적이 없으면 null
   * @param supplements 이 지불에 남은 보충(남긴 순서). 보이는 범위는 그 보충 행동({@code SUPPLEMENT_PAYMENT})과 같다(#728).
   *     없으면 빈 목록
   * @param photos 증빙 사진(단계 {@code EVIDENCE}). 보이는 범위는 사진 창구가 거른다
   * @param corrections 이 지불의 고친 내용
   * @param availableActions {@code respond}·{@code supplement}·{@code corrections}·{@code
   *     accept-all}
   */
  public record Payment(
      UUID id,
      PaymentParty payer,
      PaymentParty payee,
      long amount,
      LocalDate paidOn,
      String evidenceKind,
      PartySide recordedBySide,
      int versionNo,
      PaymentResponse response,
      Long confirmedAmount,
      ConfirmStrength confirmStrength,
      String responseReason,
      Instant respondedAt,
      Instant createdAt,
      boolean stamped,
      Instant nextRerequestAt,
      List<SupplementView> supplements,
      List<PhotoCard> photos,
      List<Correction> corrections,
      List<String> availableActions) {}

  /**
   * 지불의 낸 사람·받는 사람(지불 기록 요청 {@code payer}·{@code payee}와 같은 모양).
   *
   * @param kind 낸 사람은 {@code TENANT}·{@code LANDLORD}·{@code THIRD_PARTY}, 받는 사람은 {@code
   *     VENDOR}·{@code COUNTERPART}·{@code THIRD_PARTY}
   * @param label 제3자일 때 관계 설명. 그 밖에는 null
   */
  public record PaymentParty(String kind, String label) {}

  /**
   * 부담 안 하나(합의한 안·풀린 이전 합의·마지막 안·이견의 대상).
   *
   * @param proposalId 제안 ID
   * @param lines 줄(부담 제안 요청과 같은 모양). 비용 없음이면 빈 목록
   * @param noCost 비용 없음 안인지
   * @param proposedBySide 낸 측
   * @param proposedAt 낸 시각
   */
  public record ProposalTerms(
      UUID proposalId,
      List<MoneyLine> lines,
      boolean noCost,
      PartySide proposedBySide,
      Instant proposedAt) {}

  /**
   * 부담 안에 남긴 이견(03 E "합의 대기 → 이견(사유)").
   *
   * @param proposal 이견의 대상 안
   * @param reason 사유
   * @param at 이견을 남긴 시각
   */
  public record ProposalDispute(ProposalTerms proposal, String reason, Instant at) {}

  /**
   * 답 기다리는 부담 안.
   *
   * @param proposalId 제안 ID(답할 때 경로, 바꿀 때 {@code seenProposalId})
   * @param lines 줄. 비용 없음이면 빈 목록
   * @param noCost 비용 없음 안인지
   * @param proposedBySide 낸 측
   * @param proposedAt 낸 시각
   * @param round 회차. 화면은 이 값으로 회차와 3회째 안내를 보인다(03 1-2 "회차")
   * @param disputeReason 이 안이 역제안이면 낸 측이 앞 안에 남긴 이견 사유(03 E "이견 + 역제안"). 아니면 null
   * @param availableActions 상대 안이면 {@code agree}·{@code dispute}, 내 안이면 {@code withdraw}
   */
  public record ProposalWaiting(
      UUID proposalId,
      List<MoneyLine> lines,
      boolean noCost,
      PartySide proposedBySide,
      Instant proposedAt,
      int round,
      String disputeReason,
      List<String> availableActions) {}
}
