package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.repair.service.RepairListService;
import com.chilsuitjo.back.settlement.entity.SettlementItem;
import com.chilsuitjo.back.settlement.repository.SettlementItemRepository;
import com.chilsuitjo.back.settlement.rule.RepairCandidates;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 수리 건 후보를 센다(06 SET-2a, 4-8 {@code candidates}). 정산 조회와 후보 넣기({@code INCLUDE_CANDIDATE})가 같은 계산을
 * 쓰려고 한곳에 둔다(06 4-0 "버튼은 실제 요청과 같은 판단").
 *
 * <p>보이는 돈 사실(합의한 줄, 같이 확인한 지불 {@code PaymentsSeen.confirmed})은 홈의 돈이 남은 건과 같은 계산으로 repair가
 * 준다({@code RepairListService.settlementMoneyFacts}). 홈과 달리 수리 상태로 거르지 않는다: 거주 종료 뒤 처리 중으로 멈춘 수리 건의
 * 돈도 정산에 오른다. 공유를 그만둔 뒤에도 수리 건 상세 돈 칸과 같은 시점이다.
 */
@Component
@RequiredArgsConstructor
public class SettlementCandidateReader {

  private final RepairListService repairs;
  private final SettlementItemRepository items;

  /**
   * 그 호실의 수리 건 후보 모두(이미 넣은 수리 건 포함). 넣었는지는 {@code SettlementSheet}가 항목과 견줘 거른다.
   *
   * @throws com.chilsuitjo.back.global.error.BusinessException 호실 당사자가 아니면 {@code NOT_FOUND}
   */
  public List<RepairCandidates.Candidate> all(UUID roomRecordId, UUID memberId) {
    return RepairCandidates.of(
        repairs.settlementMoneyFacts(roomRecordId, memberId).stream()
            .map(MoneyLeftQuery::money)
            .toList());
  }

  /**
   * 아직 넣지 않았고 금액이 정해진 그 수리 건의 후보(조회의 {@code candidates}에 보이는 것). 0원, 돈이 정해지지 않음, 지불 기록 없음, 이미
   * 넣음(제외된 항목 포함, {@code SettlementSheet}와 같음), 보이지 않는 수리 건이면 비어 있다.
   */
  public Optional<RepairCandidates.Amount> openAmount(
      UUID roomRecordId, UUID settlementId, UUID memberId, UUID repairCaseId) {
    boolean placed =
        items.findBySettlementIdOrderByCreatedAtAscIdAsc(settlementId).stream()
            .map(SettlementItem::getRepairCaseId)
            .anyMatch(id -> Objects.equals(id, repairCaseId));
    if (placed) {
      return Optional.empty();
    }
    return all(roomRecordId, memberId).stream()
        .filter(c -> c.repairCaseId().equals(repairCaseId))
        .filter(RepairCandidates.Amount.class::isInstance)
        .map(RepairCandidates.Amount.class::cast)
        .findFirst();
  }
}
