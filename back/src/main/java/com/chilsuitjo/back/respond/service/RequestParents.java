package com.chilsuitjo.back.respond.service;

import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.payment.service.PaymentReader;
import com.chilsuitjo.back.repair.service.RepairListService;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 답할 기록이 속한 상위 기록(06 4-2 {@code parent}, #510·#801). 홈 "내가 답할 것"과 알림 목록이 같은 규칙을 쓴다: 대상이 진행 기록(바뀐 상황
 * 확인)이거나 지불(금액 확인·지불 고친 내용 확인)이면 그 수리 건, 그 밖에는 없음. 답은 대상으로 하고 화면은 상위 수리 상세로 간다(답할 버튼이 거기 있음).
 *
 * <p>부르는 쪽이 그 호실 당사자인지 먼저 본다(아니면 repair가 {@code NOT_FOUND}). 대상이 그 호실에 없으면(지워짐 등) 없음이다. 수리 건 ID만 주고
 * 보이는 범위는 수리 상세 API가 그대로 거른다.
 */
@Component
@RequiredArgsConstructor
class RequestParents {

  private final RepairListService repairs;
  private final PaymentReader payments;

  /** 이 규칙이 상위 기록을 찾는 대상 종류인지. 아니면 {@link #of}를 부르지 않아도 늘 없음이다. */
  static boolean applies(RequestTarget target) {
    return target != null
        && (target.kind() == TargetKind.PROGRESS_NOTE || target.kind() == TargetKind.PAYMENT);
  }

  /** 그 대상의 상위 수리 건. 없으면 null. */
  RequestTarget of(UUID roomRecordId, UUID memberId, RequestTarget target) {
    if (!applies(target)) {
      return null;
    }
    Optional<UUID> repairCase =
        switch (target.kind()) {
          case PROGRESS_NOTE ->
              repairs.repairCaseOfProgressNote(roomRecordId, memberId, target.id());
          // 금액 확인·지불 고친 내용 확인은 수리 상세의 지불 칸에서 답한다
          case PAYMENT -> payments.repairCaseOf(roomRecordId, target.id());
          default -> Optional.empty();
        };
    return repairCase.map(caseId -> RequestTarget.of(TargetKind.REPAIR_CASE, caseId)).orElse(null);
  }
}
