package com.chilsuitjo.back.payment.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 보는 사람에게 보이는 지불 하나(읽기 전용, {@code PaymentDetailReader.asSeen}). 수리 건 상세 {@code money.payments}의
 * 재료다(06 4-6). 공유 중단 뒤에는 보이는 행동을 적용한 판이다.
 *
 * @param id 지불 ID
 * @param payerKind 낸 사람 종류
 * @param payerLabel 낸 사람이 제3자일 때 관계 설명. 그 밖에는 null
 * @param payeeKind 받는 사람 종류
 * @param payeeLabel 받는 사람이 제3자일 때 관계 설명. 그 밖에는 null
 * @param amount 금액(원)
 * @param paidOn 낸 날짜
 * @param evidenceKind 증빙 종류. 없으면 null
 * @param recordedBy 기록한 측
 * @param versionNo 지금 판 번호(응답의 {@code seenVersionNo})
 * @param response 보이는 응답. 공유를 그만둔 뒤에는 그 시각까지의 응답과 보는 사람 자신의 응답 중 마지막(없으면 {@code PENDING})
 * @param confirmedAmount 보이는 응답이 맞아요면 같이 확인한 판의 금액, 아니면 null
 * @param responseReason 보이는 응답의 사유(보류·이견, 03 F). 응답 전이거나 사유가 없으면 null
 * @param respondedAt 보이는 응답을 남긴 시각. 응답 전이면 null
 * @param respondable 지금 이 측이 맞아요로 답할 수 있는지({@code AnswerSupport.canAnswer}, 지금 상태 기준). 호실 단위 거절은
 *     부르는 쪽이 더 본다
 * @param currentResponse 지금 응답(보충 가능 여부 판단에 사용)
 * @param createdAt 기록한 시각
 * @param stamped 상대가 한 번이라도 금액에 답했는지(도장). 고치기가 바로 바뀌지 않고 확인 요청이 되는지와 같다({@code
 *     CorrectableSnapshot.stamped()}). 보충으로 응답이 {@code PENDING}이 돼도 남는다. 공유를 그만둔 뒤에는 보이는 응답으로 정한다
 * @param nextRerequestAt 다음에 보충·다시 요청할 수 있는 시각. 둘 다 한 적이 없으면 null. 공유를 그만둔 뒤에는 보이는 보충·다시 요청으로 정한다
 */
public record PaymentView(
    UUID id,
    PayerKind payerKind,
    String payerLabel,
    PayeeKind payeeKind,
    String payeeLabel,
    long amount,
    LocalDate paidOn,
    String evidenceKind,
    PartySide recordedBy,
    int versionNo,
    PaymentResponse response,
    Long confirmedAmount,
    String responseReason,
    Instant respondedAt,
    boolean respondable,
    PaymentResponse currentResponse,
    Instant createdAt,
    boolean stamped,
    Instant nextRerequestAt) {}
