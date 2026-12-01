package com.chilsuitjo.back.settlement.rule;

import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.rule.AgendaStatus;
import com.chilsuitjo.back.proposal.rule.LineKind;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 수리 건에서 정산으로 올라오는 후보(03 I "후보 계산", 06 SET-2a). DB·Spring 없는 순수 함수다. 값은 부르는 쪽이 proposal(합의한 부담 줄)과
 * payment(확인된 지불)에서 읽어 넘긴다.
 *
 * <p>측마다 <b>남은 몫 = 합의한 부담 − 순 지출</b>이고, <b>순 지출 = 낸 돈 − 상대 당사자에게서 받은 돈</b>이다. 낸 돈은 그 측이 낸 확인된 지불
 * 모두(업체·제3자·상대 당사자에게 낸 것), 받은 돈은 상대 측이 받는 사람을 "상대 당사자"로 남긴 확인된 지불이다. 한쪽은 덜 냈고(남은 몫 &gt; 0) 다른 쪽은 더
 * 냈을 때(남은 몫 &lt; 0)만 둘 사이에 오갈 금액이 있고, 그 금액은 두 크기 중 작은 쪽이다. 나머지는 제3자와의 몫이라 정산에 올리지 않는다(제3자 몫 제외).
 * 0원이면 후보가 없다.
 *
 * <p>방향은 정산 항목 줄의 종류로 나타낸다: 집주인이 세입자에게 줄 돈이면 {@link LineKind#ADD}(반환에 더함), 세입자가 집주인에게 줄 돈이면 {@link
 * LineKind#DEDUCT}(반환에서 뺌).
 *
 * <p>돈 상태가 미정·합의 대기·이견인 수리 건은 금액을 정하지 않고 {@link Undecided}로 돌려준다(03 I "돈이 미정·이견인 수리 건은 바로 확인 대기
 * 칸"). 다만 지불 기록이 하나도 없는 수리 건은 올리지 않는다. 합의 뒤 바꾸자는 안이 있어도 합의가 그대로 쓰인다(03 1-2).
 */
public final class RepairCandidates {

  private RepairCandidates() {}

  /**
   * 수리 건 하나의 돈.
   *
   * @param repairCaseId 수리 건
   * @param status 수리비 나누기 안건의 지금 상태
   * @param agreedLines 합의한 안의 줄({@code TENANT}·{@code LANDLORD}·{@code THIRD_PARTY}). 합의가 없거나 비용
   *     없음이면 빈 목록
   * @param confirmedPayments 상대가 확인한 지불(같이 확인한 판의 금액)
   * @param anyPayment 확인 전 지불까지 포함해 지불 기록이 하나라도 있는지({@code PaymentService.hasMoney})
   * @throws IllegalArgumentException 비용 없음인데 상대 당사자에게 준 돈 말고 확인된 지불의 합이 0이 아니면. 비용 없음은 그 합(기준 금액,
   *     {@code PaymentService.confirmedTotal})이 0일 때만 제안·동의되고, 지불이 확인되면 합의가 풀리므로({@code
   *     ProposalTransitions.fits}) 이 상태는 연결 코드의 버그다(#508)
   */
  public record RepairMoney(
      UUID repairCaseId,
      AgendaStatus status,
      List<MoneyLine> agreedLines,
      List<ConfirmedPayment> confirmedPayments,
      boolean anyPayment) {

    public RepairMoney {
      Objects.requireNonNull(repairCaseId, "repairCaseId");
      Objects.requireNonNull(status, "status");
      agreedLines = List.copyOf(agreedLines);
      confirmedPayments = List.copyOf(confirmedPayments);
      if (status == AgendaStatus.AGREED && agreedLines.isEmpty()) {
        throw new IllegalArgumentException("합의한 수리비 나누기에는 줄이 있어야 해요");
      }
      if (!anyPayment && !confirmedPayments.isEmpty()) {
        throw new IllegalArgumentException("확인된 지불이 있으면 지불 기록이 있어요");
      }
      if (status == AgendaStatus.NO_COST && requiredTotal(confirmedPayments) != 0) {
        throw new IllegalArgumentException("비용 없음인데 확인된 지불이 있어요: " + repairCaseId);
      }
    }

    /** 수리비 나누기 기준 금액과 같은 합: 받는 사람이 상대 당사자인 지불은 당사자끼리 주고받은 돈이라 뺀다. */
    private static long requiredTotal(List<ConfirmedPayment> payments) {
      long sum = 0;
      for (ConfirmedPayment payment : payments) {
        if (payment.payee() != PayeeKind.COUNTERPART) {
          sum = Math.addExact(sum, payment.amount());
        }
      }
      return sum;
    }
  }

  /** 상대가 확인한 지불 하나. */
  public record ConfirmedPayment(PayerKind payer, PayeeKind payee, long amount) {

    public ConfirmedPayment {
      Objects.requireNonNull(payer, "payer");
      Objects.requireNonNull(payee, "payee");
      if (amount < 0) {
        throw new IllegalArgumentException("지불 금액은 0 이상이에요");
      }
    }
  }

  /** 정산에 올라오는 후보. */
  public sealed interface Candidate permits Amount, Undecided {

    UUID repairCaseId();
  }

  /**
   * 오갈 금액이 정해진 후보.
   *
   * @param kind {@link LineKind#ADD}(집주인 → 세입자) 또는 {@link LineKind#DEDUCT}(세입자 → 집주인)
   * @param amount 0보다 큰 금액
   */
  public record Amount(UUID repairCaseId, LineKind kind, long amount) implements Candidate {

    /** 이 후보를 정산 항목 안의 금액 줄로(후보 넣기의 첫 안, 수리 건 금액이 바뀐 뒤 다시 묻는 안). */
    public MoneyLine line() {
      return new MoneyLine(kind, null, amount);
    }
  }

  /** 돈이 아직 정해지지 않은 수리 건(미정·합의 대기·이견이고 지불 기록이 있음). */
  public record Undecided(UUID repairCaseId) implements Candidate {}

  /** 수리 건마다 후보. 오갈 금액이 0원인 수리 건과 지불 기록이 없는 미정 수리 건은 빠진다. 순서는 받은 순서다. */
  public static List<Candidate> of(List<RepairMoney> repairs) {
    return repairs.stream().map(RepairCandidates::of).flatMap(Optional::stream).toList();
  }

  /**
   * 수리 건 하나의 후보. 오갈 금액이 0원이면 비어 있다. 돈이 정해지지 않았어도 지불 기록이 하나도 없으면(확인 전 포함) 정산에 올릴 돈이 없어 비어
   * 있다(decisions 2026-11-29). 그 수리 건은 수리 건 화면에만 그대로 보이고, 지불을 남기면 다음 조회부터 확인 대기로 올라온다.
   *
   * @throws IllegalArgumentException 수리비 나누기에 없는 상태({@code EXCLUDED})이거나 부담 줄이 아닌 줄이 있으면(부르는 쪽 버그)
   */
  public static Optional<Candidate> of(RepairMoney repair) {
    return switch (repair.status()) {
      case NONE, PENDING, DISPUTE ->
          repair.anyPayment()
              ? Optional.of(new Undecided(repair.repairCaseId()))
              : Optional.empty();
      case AGREED, NO_COST -> settled(repair);
      case EXCLUDED -> throw new IllegalArgumentException("수리비 나누기에는 제외 상태가 없어요");
    };
  }

  private static Optional<Candidate> settled(RepairMoney repair) {
    List<MoneyLine> lines =
        repair.status() == AgendaStatus.NO_COST ? List.of() : repair.agreedLines();
    long tenantLeft = burden(lines, LineKind.TENANT) - net(repair, PayerKind.TENANT);
    long landlordLeft = burden(lines, LineKind.LANDLORD) - net(repair, PayerKind.LANDLORD);
    if (landlordLeft > 0 && tenantLeft < 0) {
      return Optional.of(
          new Amount(repair.repairCaseId(), LineKind.ADD, Math.min(landlordLeft, -tenantLeft)));
    }
    if (tenantLeft > 0 && landlordLeft < 0) {
      return Optional.of(
          new Amount(repair.repairCaseId(), LineKind.DEDUCT, Math.min(tenantLeft, -landlordLeft)));
    }
    return Optional.empty();
  }

  private static long burden(List<MoneyLine> lines, LineKind side) {
    long sum = 0;
    for (MoneyLine line : lines) {
      switch (line.kind()) {
        case TENANT, LANDLORD, THIRD_PARTY -> {
          if (line.kind() == side) {
            sum = Math.addExact(sum, line.amount());
          }
        }
        default -> throw new IllegalArgumentException("수리비 나누기 줄이 아니에요: " + line.kind());
      }
    }
    return sum;
  }

  /** 그 측의 순 지출 = 낸 돈 − 상대 당사자에게서 받은 돈. */
  private static long net(RepairMoney repair, PayerKind side) {
    PayerKind other = side == PayerKind.TENANT ? PayerKind.LANDLORD : PayerKind.TENANT;
    long net = 0;
    for (ConfirmedPayment payment : repair.confirmedPayments()) {
      if (payment.payer() == side) {
        net = Math.addExact(net, payment.amount());
      } else if (payment.payer() == other && payment.payee() == PayeeKind.COUNTERPART) {
        net = Math.subtractExact(net, payment.amount());
      }
    }
    return net;
  }
}
