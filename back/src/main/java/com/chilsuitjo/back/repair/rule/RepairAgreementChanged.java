package com.chilsuitjo.back.repair.rule;

import java.util.Objects;
import java.util.UUID;

/**
 * 수리비 나누기의 합의가 바뀌었다는 도메인 이벤트(09 2장 "아래에서 위로 알릴 때"). 새로 합의됐거나(상대 동의) 바탕 금액이 바뀌어 합의가 풀렸을 때 낸다. 기다리는
 * 안만 바뀐 것(제안·바꾸기·이견·철회)으로는 내지 않는다: 합의 뒤 바꾸자는 안은 동의 전까지 지금 합의가 쓰인다(03 1-2).
 *
 * <p>듣는 쪽: settlement(그 수리 건에서 온 정산 항목을 다시 확인 대기로, 06 SET-2c). 같은 트랜잭션의 동기 이벤트이고 {@code
 * RepairAgendaHeadStore.save}가 head를 옮긴 뒤에 낸다. 듣는 쪽은 새 값을 repair에서 다시 읽는다.
 *
 * @param roomRecordId 호실 기록
 * @param repairCaseId 합의가 바뀐 수리 건
 */
public record RepairAgreementChanged(UUID roomRecordId, UUID repairCaseId) {

  public RepairAgreementChanged {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(repairCaseId, "repairCaseId");
  }
}
