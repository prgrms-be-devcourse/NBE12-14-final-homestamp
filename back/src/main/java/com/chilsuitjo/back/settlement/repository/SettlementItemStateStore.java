package com.chilsuitjo.back.settlement.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.settlement.entity.SettlementItem;
import com.chilsuitjo.back.settlement.rule.SettlementState;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 정산 항목 넣기({@code ADD_SETTLEMENT_ITEM} 직접 입력, {@code INCLUDE_CANDIDATE} 후보 넣기, 06 SET-2)의 저장 방법. 항목
 * 행만 만들고, 금액·방향·사유는 같은 요청의 다음 단계({@code PROPOSE}, 돈 안건 장치)가 첫 제안으로 남긴다. 규칙은 {@code
 * SettlementTransitions}가 본다.
 */
@Component
@RequiredArgsConstructor
public class SettlementItemStateStore {

  private final SettlementRepository settlements;
  private final SettlementItemRepository items;
  private final ActionRequestContext requestContext;

  /**
   * 직접 입력한 항목을 넣는 저장 방법. 요청마다 새로 만든다: 만든 항목 ID를 {@link Adding#createdId}로 다음 단계에 넘긴다.
   *
   * @param settlementId 항목을 넣을 정산
   * @param category 종류(30자 이하)
   */
  public Adding addingManual(UUID settlementId, String category) {
    return new Adding(settlementId, null, category, () -> {});
  }

  /**
   * 수리 건 후보를 넣는 저장 방법(03 I "후보 넣기"). 종류는 {@link SettlementItem#forRepairCase}가 정하고 부위는 수리 건을 따른다.
   *
   * @param settlementId 항목을 넣을 정산
   * @param repairCaseId 넣을 후보의 수리 건
   * @param recheck 호실을 잠근 뒤 후보가 아직 같은지 본다. 다르면 예외를 던진다(잠그기 전에 센 금액으로 첫 안을 만들었으므로)
   */
  public Adding addingCandidate(UUID settlementId, UUID repairCaseId, Runnable recheck) {
    return new Adding(
        settlementId,
        Objects.requireNonNull(repairCaseId, "repairCaseId"),
        null,
        Objects.requireNonNull(recheck, "recheck"));
  }

  /** 항목 하나를 넣는 단계. */
  public final class Adding implements StateStore<SettlementState> {

    private final UUID settlementId;
    private final UUID repairCaseId;
    private final String category;
    private final Runnable recheck;
    private UUID createdId;

    private Adding(UUID settlementId, UUID repairCaseId, String category, Runnable recheck) {
      this.settlementId = settlementId;
      this.repairCaseId = repairCaseId;
      this.category = category;
      this.recheck = recheck;
    }

    /** 이 단계가 만든 항목. 같은 키로 다시 온 요청이면 처음 만든 항목이다. 아직 저장 전이면 null. */
    public UUID createdId() {
      return createdId;
    }

    /**
     * 그 호실의 정산이면 열린 상태다. 다른 호실의 정산이면 {@code NOT_FOUND}(ROOM-2a). 같은 키로 다시 온 요청은 만든 항목을 대상으로 다시 읽으므로
     * 그 항목을 기억해 다음 단계에 넘긴다. 후보 넣기는 처음 요청일 때만 잠근 뒤 후보를 다시 본다(다시 온 요청은 이미 넣어 후보가 아니다).
     */
    @Override
    public SettlementState load(ActionCommand command) {
      if (command.target() != null) {
        createdId = command.target().id();
      }
      settlements
          .findById(settlementId)
          .filter(s -> s.getRoomRecordId().equals(command.roomRecordId()))
          .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
      if (createdId == null) {
        recheck.run();
      }
      return SettlementState.OPENED;
    }

    /** 항목 행을 만든다. 처음 상태는 확인 대기이고 첫 안은 다음 단계가 붙인다. */
    @Override
    public SavedState save(ActionCommand command, SettlementState next) {
      SettlementItem item =
          repairCaseId == null
              ? SettlementItem.forManual(
                  command.roomRecordId(), settlementId, null, category, requestContext.at())
              : SettlementItem.forRepairCase(
                  command.roomRecordId(), settlementId, repairCaseId, requestContext.at());
      SettlementItem row = items.save(item);
      createdId = row.getId();
      return SavedState.created(ActionTarget.of(TargetKind.SETTLEMENT_ITEM, row.getId()));
    }
  }
}
