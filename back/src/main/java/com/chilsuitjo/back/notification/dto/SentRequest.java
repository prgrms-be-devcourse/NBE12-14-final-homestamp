package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.NoticeLine;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 보는 측이 보낸 응답 요청 하나와 그 요청의 통지 상태({@code NoticeStatusQuery}, 06 NOTI-4a·4-9 "조회 응답 안").
 *
 * @param requestId 응답 요청 ID
 * @param request 요청의 종류·대상·상태·시각({@link RequestView}와 같은 값)
 * @param line 지금 보일 한 줄. 보일 통지가 없으면 null(통지 없음을 "보냈어요"로 꾸미지 않는다)
 * @param renotified {@code line}이 재통지의 상태면 true("다시 알렸어요 · …")
 * @param remainingUntil 남은 시간을 셀 기한(06 NOTI-4b). 기다리는 중이고 기다림이 시작됐을 때(전달·열람·문자를 끈 회원의 알림 생성)만 있다.
 *     미확인 기한이 정해졌으면 그것, 아니면 재통지 기한 + {@code wait.unconfirmed}(03 1-1 "받으면 그때부터 72시간"). 재통지가 닿기 전에는
 *     추정값이라 실제 기한보다 이를 수 있다. 추정이 이미 지났으면 null이다(재통지가 늦거나 실패해도 요청은 기다림)
 * @param remainingEstimated {@code remainingUntil}이 추정값이면 true, 미확인 기한(확정)이거나 없으면 false
 * @param history 이 요청의 통지 전부(요청 통지·재통지, 만든 순서). 없으면 빈 목록
 */
public record SentRequest(
    UUID requestId,
    RequestView request,
    NoticeLine line,
    boolean renotified,
    Instant remainingUntil,
    boolean remainingEstimated,
    List<NoticeStep> history) {

  public SentRequest {
    Objects.requireNonNull(requestId, "requestId");
    Objects.requireNonNull(request, "request");
    history = List.copyOf(history);
    if (line == null && renotified) {
      throw new IllegalArgumentException("한 줄이 없으면 재통지 표시도 없어요");
    }
  }
}
