package com.chilsuitjo.back.settlement.rule;

import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.rule.LineKind;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Amount;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Candidate;
import com.chilsuitjo.back.settlement.rule.RepairCandidates.Undecided;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 정산 세 칸과 합의된 항목으로 계산한 금액(03 I, 06 SET-3a). DB·Spring 없는 순수 함수다.
 *
 * <ul>
 *   <li>세 칸: 합의됨 / 확인 기다림·확인 없음 / 이견(00 개요 3, 06 S-15). 제외된 항목은 어느 칸에도 없다. 돈이 정해지지 않은 수리 건은 바로 확인
 *       기다림 칸이다(03 I)
 *   <li><b>합의된 항목으로 계산한 금액 = 보증금 − 합의된 공제 + 합의된 추가</b>(03 I). 합의 뒤 바꾸자는 안이 있어도 지금 합의로 센다(03 1-2).
 *       보증금이 둘 다 확인되기 전이면 계산 금액은 없고, 적힌 보증금으로 계산한 참고값을 따로 준다(03 I 보증금 제안 "확인 전에도 정산은 막히지 않음")
 *   <li>합의되지 않은 항목은 계산에 넣지 않고 금액만 방향별로 따로 더한다(SET-3a "−150,000은 따로 보인다")
 *   <li>후보 가운데 이미 정산 항목으로 넣은 수리 건은 후보에서 뺀다(그 항목이 칸에 보임)
 * </ul>
 */
public final class SettlementSheet {

  private SettlementSheet() {}

  /**
   * 보증금.
   *
   * @param agreedAmount 둘 다 확인한 보증금. 없으면 null
   * @param proposedAmount 확인 전에 적힌 보증금(기다리는 안). 없으면 null
   */
  public record Deposit(Long agreedAmount, Long proposedAmount) {

    public static final Deposit NOT_ENTERED = new Deposit(null, null);
  }

  /**
   * 정산 항목 하나.
   *
   * @param id 정산 항목
   * @param repairCaseId 수리 건에서 온 항목이면 그 수리 건, 직접 입력이면 null
   * @param status 항목 상태
   * @param agreed 합의한 안의 줄({@code DEDUCT}·{@code ADD}). 합의됨이면 꼭 있다
   * @param open 정해지지 않은 금액으로 보일 안의 줄(기다리는 안, 이견이면 마지막 안). 없으면 null
   */
  public record Item(
      UUID id, UUID repairCaseId, SettlementItemStatus status, MoneyLine agreed, MoneyLine open) {

    public Item {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(status, "status");
      if (status == SettlementItemStatus.AGREED && agreed == null) {
        throw new IllegalArgumentException("합의된 정산 항목에는 합의한 줄이 있어야 해요");
      }
      requireItemLine(agreed);
      requireItemLine(open);
    }
  }

  /**
   * 계산 결과.
   *
   * @param agreed 합의됨 칸
   * @param pending 확인 기다림·확인 없음 칸의 정산 항목
   * @param undecidedRepairs 확인 기다림 칸에 함께 보일, 돈이 정해지지 않은 수리 건
   * @param dispute 이견 칸
   * @param candidates 아직 넣지 않은, 금액이 정해진 수리 건 후보
   * @param calculatedAmount 합의된 항목으로 계산한 금액. 보증금 확인 전이면 null
   * @param referenceAmount 보증금 확인 전, 적힌 보증금으로 계산한 참고값. 보증금이 확인됐거나 적힌 것이 없으면 null
   * @param openDeduct 합의되지 않은 공제의 합
   * @param openAdd 합의되지 않은 추가의 합
   */
  public record Sheet(
      List<Item> agreed,
      List<Item> pending,
      List<UUID> undecidedRepairs,
      List<Item> dispute,
      List<Amount> candidates,
      Long calculatedAmount,
      Long referenceAmount,
      long openDeduct,
      long openAdd) {}

  /** 보증금·정산 항목·수리 건 후보로 세 칸과 계산 금액을 만든다. 칸 안의 순서는 받은 순서다. */
  public static Sheet of(Deposit deposit, List<Item> items, List<Candidate> candidates) {
    Objects.requireNonNull(deposit, "deposit");
    List<Item> agreed = new ArrayList<>();
    List<Item> pending = new ArrayList<>();
    List<Item> dispute = new ArrayList<>();
    Set<UUID> placedRepairs = new HashSet<>();
    long agreedDeduct = 0;
    long agreedAdd = 0;
    long openDeduct = 0;
    long openAdd = 0;
    for (Item item : items) {
      if (item.repairCaseId() != null) {
        placedRepairs.add(item.repairCaseId());
      }
      switch (item.status()) {
        case AGREED -> {
          agreed.add(item);
          if (item.agreed().kind() == LineKind.DEDUCT) {
            agreedDeduct = Math.addExact(agreedDeduct, item.agreed().amount());
          } else {
            agreedAdd = Math.addExact(agreedAdd, item.agreed().amount());
          }
        }
        case PENDING, DISPUTE -> {
          (item.status() == SettlementItemStatus.PENDING ? pending : dispute).add(item);
          if (item.open() != null) {
            if (item.open().kind() == LineKind.DEDUCT) {
              openDeduct = Math.addExact(openDeduct, item.open().amount());
            } else {
              openAdd = Math.addExact(openAdd, item.open().amount());
            }
          }
        }
        case EXCLUDED -> {}
      }
    }
    List<Amount> shownCandidates = new ArrayList<>();
    List<UUID> undecided = new ArrayList<>();
    for (Candidate candidate : candidates) {
      if (placedRepairs.contains(candidate.repairCaseId())) {
        continue;
      }
      switch (candidate) {
        case Amount amount -> shownCandidates.add(amount);
        case Undecided u -> undecided.add(u.repairCaseId());
      }
    }
    return new Sheet(
        List.copyOf(agreed),
        List.copyOf(pending),
        List.copyOf(undecided),
        List.copyOf(dispute),
        List.copyOf(shownCandidates),
        deposit.agreedAmount() == null
            ? null
            : apply(deposit.agreedAmount(), agreedDeduct, agreedAdd),
        deposit.agreedAmount() == null && deposit.proposedAmount() != null
            ? apply(deposit.proposedAmount(), agreedDeduct, agreedAdd)
            : null,
        openDeduct,
        openAdd);
  }

  private static long apply(long deposit, long deduct, long add) {
    return Math.addExact(Math.subtractExact(deposit, deduct), add);
  }

  private static void requireItemLine(MoneyLine line) {
    if (line != null && line.kind() != LineKind.DEDUCT && line.kind() != LineKind.ADD) {
      throw new IllegalArgumentException("정산 항목 줄이 아니에요: " + line.kind());
    }
  }
}
