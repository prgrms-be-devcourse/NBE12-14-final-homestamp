package com.chilsuitjo.back.settlement.dto;

import com.chilsuitjo.back.correction.dto.CorrectionView;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.settlement.rule.DepositStatus;
import com.chilsuitjo.back.settlement.rule.SettlementItemSource;
import com.chilsuitjo.back.settlement.rule.SettlementItemStatus;
import com.chilsuitjo.back.settlement.rule.TransferDirection;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 정산 화면(S-15, 06 4-8 {@code GET /api/settlements/{id}}).
 *
 * <p>"차이 ○원"(SET-4a)은 화면이 {@code sheet.calculatedAmount}와 송금 합계로 센다. 후보 넣기(SET-2c, #513)는 아직 없다.
 *
 * @param id 정산
 * @param roomRecordId 호실 기록
 * @param mySide 보는 사람의 측
 * @param depositStatus 보증금 상태(화면 말은 "보증금 확인 전"/"둘 다 확인", 06 SET-1b)
 * @param deposit 보증금 금액(둘 다 확인한 금액과 답 기다리는 금액, SET-1)
 * @param items 정산 항목, 넣은 순서대로(SET-2). 제외된 항목도 이력으로 담는다
 * @param candidates 아직 정산 항목으로 넣지 않은, 오갈 금액이 정해진 수리 건 후보(SET-2a), 수리 건 등록 순. 0원이면 없다
 * @param sheet 세 칸과 합의된 항목으로 계산한 금액, 정해지지 않은 금액(SET-3a)
 * @param snapshotNo 정산 모습 번호. 끝내기 확인 때 {@code seenVersionNo}로 돌려보낸다(06 SET-5e)
 * @param createdAt 정산을 연 시각
 * @param settled 정산 완료인지(확인·혼자 끝내기·자동 마감)
 * @param finishRequestedBy 지금 열린(기다림·미확인) 정산 끝내기 요청을 보낸 측. 없으면 null
 * @param unansweredForMe 이 호실에서 내가 아직 답하지 않은 확인 요청 수(기다림·미확인, 06 SET-5g). 내가 요청한 쪽인 요청은 세지 않는다
 * @param transfers 송금 기록, 기록한 순서대로(SET-4)
 * @param confirmedRefund 상대가 확인한 반환 합계(같은 송금으로 묶인 기록은 한 번만, SET-4b·4e)
 * @param confirmedExtra 상대가 확인한 추가 송금 합계(같은 규칙)
 * @param availableActions 지금 이 사람이 누를 수 있는 행동. 이름은 API 끝 단어와 같다(06 4-0 "할 수 있는 행동")
 */
public record SettlementDetail(
    UUID id,
    UUID roomRecordId,
    PartySide mySide,
    DepositStatus depositStatus,
    Deposit deposit,
    List<Item> items,
    List<Candidate> candidates,
    Sheet sheet,
    int snapshotNo,
    Instant createdAt,
    boolean settled,
    PartySide finishRequestedBy,
    int unansweredForMe,
    List<Transfer> transfers,
    long confirmedRefund,
    long confirmedExtra,
    List<String> availableActions) {

  /**
   * 보증금(SET-1). 화면 말에는 제안·합의를 쓰지 않는다(06 SET-1b: "○○ 님이 적은 보증금 · 계약서와 같나요?", "보증금 10,000,000 · 둘 다
   * 확인 ✓").
   *
   * @param agreedAmount 둘 다 확인한 보증금. 아직 없으면 null
   * @param waiting 답을 기다리는 보증금 금액. 없으면 null. 둘 다 확인한 뒤 다시 적은 것이면 확인될 때까지 {@code agreedAmount}가 그대로다
   */
  public record Deposit(Long agreedAmount, DepositWaiting waiting) {}

  /**
   * 답을 기다리는 보증금 금액 하나.
   *
   * @param proposalId 그 금액의 안. 답은 {@code POST /api/proposals/{id}/agree}([맞아요])·{@code
   *     dispute}([아니에요 · 다른 금액])
   * @param amount 적은 금액
   * @param proposedBySide 적은 측
   * @param proposedAt 적은 시각
   * @param availableActions 이 안에 지금 누를 수 있는 행동({@code agree}·{@code dispute}, 적지 않은 측만)
   */
  public record DepositWaiting(
      UUID proposalId,
      long amount,
      PartySide proposedBySide,
      Instant proposedAt,
      List<String> availableActions) {}

  /**
   * 정산 항목 하나(SET-2, 03 I). 금액·방향·사유는 한 안이다.
   *
   * @param id 항목
   * @param source 출처(수리 건·직접 입력)
   * @param repairCaseId 수리 건에서 온 항목이면 그 수리 건. 아니면 null
   * @param category 종류
   * @param status 상태(확인 대기·합의됨·이견·제외됨)
   * @param createdAt 넣은 시각
   * @param agreed 지금 합의(정산 계산에 쓰는 것). 없으면 null. 바꾸자는 안이 기다려도 상대가 동의할 때까지 그대로다
   * @param waiting 답을 기다리는 안. 없으면 null
   * @param last 합의도 기다리는 안도 없을 때(이견 뒤, 정산 완료로 닫힌 뒤) 마지막으로 낸 안. 화면이 "청소비 · 이견"만이 아니라 무엇에 이견인지 보이게
   *     한다. 합의나 기다리는 안이 있으면 null. 공유를 그만둔 시각 뒤 상대가 낸 안은 건너뛴다
   * @param availableActions 이 항목에 지금 누를 수 있는 행동({@code exclude}, 직접 입력 항목의 {@code
   *     proposals}([바꾸기]))
   */
  public record Item(
      UUID id,
      SettlementItemSource source,
      UUID repairCaseId,
      String category,
      SettlementItemStatus status,
      Instant createdAt,
      ItemTerms agreed,
      ItemWaiting waiting,
      ItemProposal last,
      List<String> availableActions) {}

  /**
   * 수리 건에서 온 정산 후보 하나(SET-2a, 03 I "후보 계산"). 순 지출로 센 두 당사자 사이에 오갈 금액이고 제3자 몫은 뺀다.
   *
   * @param repairCaseId 수리 건
   * @param direction {@code ADD}(집주인 → 세입자, 반환에 더함)·{@code DEDUCT}(세입자 → 집주인, 반환에서 뺌)
   * @param amount 0보다 큰 금액
   */
  public record Candidate(UUID repairCaseId, LineKind direction, long amount) {}

  /**
   * 정산 세 칸과 계산(SET-3a, 03 I). 칸은 {@code items}의 항목 ID로 준다. 제외된 항목은 어느 칸에도 없다.
   *
   * @param agreedItemIds 합의됨 칸
   * @param pendingItemIds 확인 기다림·확인 없음 칸의 정산 항목
   * @param undecidedRepairCaseIds 확인 기다림 칸에 함께 보일, 돈이 미정·합의 대기·이견이고 지불 기록이 있는 수리 건(아직 넣지 않은 것)
   * @param disputeItemIds 이견 칸
   * @param calculatedAmount 합의된 항목으로 계산한 금액 = 둘 다 확인한 보증금 − 합의된 공제 + 합의된 추가. 보증금 확인 전이면 null
   * @param referenceAmount 보증금 확인 전, 답 기다리는 보증금으로 계산한 참고값(SET-1a). 보증금이 확인됐거나 적힌 것이 없으면 null
   * @param openDeduct 합의되지 않은(확인 기다림·이견) 공제 금액의 합. 계산에는 넣지 않는다
   * @param openAdd 합의되지 않은 추가 금액의 합
   */
  public record Sheet(
      List<UUID> agreedItemIds,
      List<UUID> pendingItemIds,
      List<UUID> undecidedRepairCaseIds,
      List<UUID> disputeItemIds,
      Long calculatedAmount,
      Long referenceAmount,
      long openDeduct,
      long openAdd) {}

  /**
   * 이미 끝난(답을 받았거나 닫힌) 정산 항목 안 하나. 누를 행동은 없다.
   *
   * @param proposalId 그 안
   * @param exclude 빼기 안인지
   * @param terms 안의 내용({@link ItemWaiting#terms()}와 같음)
   * @param proposedBySide 낸 측
   * @param proposedAt 낸 시각
   */
  public record ItemProposal(
      UUID proposalId,
      boolean exclude,
      ItemTerms terms,
      PartySide proposedBySide,
      Instant proposedAt) {}

  /**
   * 정산 항목의 한 안의 내용.
   *
   * @param direction {@code DEDUCT}(보증금에서 뺌)·{@code ADD}(더함)
   * @param amount 금액
   * @param reason 사유
   */
  public record ItemTerms(LineKind direction, long amount, String reason) {}

  /**
   * 답을 기다리는 정산 항목 안.
   *
   * @param proposalId 그 안. 답은 {@code POST /api/proposals/{id}/agree}·{@code dispute}
   * @param exclude 빼기 안인지(동의하면 제외됨)
   * @param terms 금액 안의 내용. 빼기 안이면 방향·금액 없이 사유만({@code direction} null, {@code amount} 0)
   * @param proposedBySide 낸 측
   * @param proposedAt 낸 시각
   * @param disputeReason 이 안이 역제안이면 낸 측이 앞 안에 남긴 이견 사유(03 E "이견 + 역제안"). 새 안의 근거는 {@code
   *     terms.reason}이다. 역제안이 아니면 null
   * @param availableActions 이 안에 지금 누를 수 있는 행동. 내지 않은 측은 {@code agree}·{@code dispute}, 낸 측은 합의가 있을
   *     때(합의 뒤 바꾸자는 안)만 {@code withdraw}({@code POST /api/proposals/{id}/withdraw}). 합의 없는 안은 거두지
   *     못한다(빼기 제안으로 무름, decisions 2026-11-30)
   */
  public record ItemWaiting(
      UUID proposalId,
      boolean exclude,
      ItemTerms terms,
      PartySide proposedBySide,
      Instant proposedAt,
      String disputeReason,
      List<String> availableActions) {}

  /**
   * 송금 기록 하나.
   *
   * @param id 송금
   * @param direction 반환·추가 송금
   * @param recordedBySide 기록한 측. 보내는 측이면 보낸 기록, 받는 측이면 [받았어요(혼자)]
   * @param amount 지금 판의 금액
   * @param paidOn 지금 판의 날짜
   * @param versionNo 지금 판 번호. 응답 때 {@code seenVersionNo}로 보낸다
   * @param response 기록을 남기지 않은 측의 응답(PENDING이면 "○○ 님 확인 기다림")
   * @param confirmedAmount 상대가 확인한 판의 금액. 확인 전이면 null
   * @param sameAsTransferId 같은 송금으로 묶인 보낸 쪽 기록. 없으면 null
   * @param receiptConfirmedAt 상대가 맞아요를 누른 시각. 없으면 null
   * @param createdAt 기록한 시각
   * @param corrections 이 송금의 고친 내용(확인 뒤 고치면 원래 기록과 나란히, SET-4d)
   * @param availableActions 이 송금에 지금 누를 수 있는 행동({@code respond}, 기록한 측의 {@code corrections})
   */
  public record Transfer(
      UUID id,
      TransferDirection direction,
      PartySide recordedBySide,
      long amount,
      LocalDate paidOn,
      int versionNo,
      AckState response,
      Long confirmedAmount,
      UUID sameAsTransferId,
      Instant receiptConfirmedAt,
      Instant createdAt,
      List<TransferCorrection> corrections,
      List<String> availableActions) {}

  /**
   * 송금의 고친 내용 하나. 칸은 {@link CorrectionView}와 같고, 수리 지불의 고친 내용처럼 지금 누를 수 있는 행동을 더한다(06 4-8, 03 G).
   *
   * @param availableActions 이 고친 내용에 지금 누를 수 있는 행동: 상대의 {@code respond}, 고친 측의 {@code withdraw}(기다릴
   *     때)· {@code resubmit}(거절된 마지막 것, 다시 요청 간격 뒤). 실제 요청과 같은 판단이다
   */
  public record TransferCorrection(
      UUID id,
      String field,
      Object newValue,
      PartySide requestedBySide,
      String reason,
      CorrectionStatus status,
      AckState answer,
      String answerReason,
      Instant answeredAt,
      ClosedReason closedReason,
      Instant createdAt,
      List<CorrectionView.Response> responses,
      List<String> availableActions) {

    public TransferCorrection {
      responses = List.copyOf(responses);
      availableActions = List.copyOf(availableActions);
    }

    /** 보이는 고친 내용(공유 중단이면 그 시각까지로 다시 본 것)에 행동을 붙인다. */
    public static TransferCorrection of(CorrectionView view, List<String> availableActions) {
      return new TransferCorrection(
          view.id(),
          view.field(),
          view.newValue(),
          view.requestedBySide(),
          view.reason(),
          view.status(),
          view.answer(),
          view.answerReason(),
          view.answeredAt(),
          view.closedReason(),
          view.createdAt(),
          view.responses(),
          availableActions);
    }
  }
}
