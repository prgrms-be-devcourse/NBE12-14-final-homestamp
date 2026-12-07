import { endpoints } from "./endpoints"
import type { HttpRequest } from "./http-client"

// 보낸 쪽 통지 상태(06 4-9 `GET /api/rooms/{id}/sent-requests`, NOTI-4, #536).
// 보는 사람 측이 요청한 응답 요청만 와요(받는 쪽은 빈 목록). 번호·링크·미룬 이유·보낼 예정 시각은 오지 않아요.

// 지금 가장 앞선 상태 한 줄. 통지가 없으면 null(줄을 보이지 않아요)
export type NoticeLine =
  "SOON" | "LATER" | "SENT" | "DELIVERED" | "VIEWED" | "FAILED" | "IN_APP"

// 최종 실패의 원인 가운데 받는 사람 탓이 아닌 것(06 4-9 history[].failureCause, #588, decisions 2026-12-07).
// OPERATIONAL: 우리 쪽 원인으로 확인됨, OPERATIONAL_SUSPECTED: 우리 쪽 원인으로 보이지만 확인되지 않음(업체에 넘기지 못한 채 포기 포함).
// null: 받는 쪽 실패이거나 전달 결과를 확인 기한(3일)까지 모름, 또는 실패가 아님. 어느 값도 상대가 받지 않았다는 확정이 아니에요
export type NoticeFailureCause = "OPERATIONAL" | "OPERATIONAL_SUSPECTED"

// 알림 이력 한 칸. 시각은 서버가 저장한 값 그대로이고 없으면 null이에요
export interface SentRequestStep {
  kind: "INVITE" | "REQUEST" | "RENOTIFY" | "SETTLEMENT_INVITE" | "INFO"
  channel: "SMS" | "IN_APP"
  status: "REQUESTED" | "SENT" | "DELIVERED" | "VIEWED" | "FAILED" | "CANCELLED"
  requestedAt: string | null
  sentAt: string | null
  deliveredAt: string | null
  viewedAt: string | null
  failedAt: string | null
  cancelledAt: string | null
  // 이 칸이 없는 이전 서버 응답은 null로 읽어요
  failureCause?: NoticeFailureCause | null
}

export interface SentRequestBody {
  requestId: string
  // 응답 요청 종류(05 response_request.kind)
  kind: string
  // 요청이 가리키는 기록(TargetKind와 ID)
  target: { kind: string; id: string }
  status: "WAITING" | "ANSWERED" | "UNCONFIRMED" | "WITHDRAWN" | "CLOSED"
  line: NoticeLine | null
  // line이 재통지의 상태면 true("다시 알렸어요 · …")
  renotified: boolean
  // 기다림이 시작된 뒤에만(NOTI-4b). 지난 추정이면 null
  remainingUntil: string | null
  // remainingUntil이 추정(재통지 기한 + 24시간)이면 true
  remainingEstimated: boolean
  // [다시 보내기]를 띄울 통지 ID(NOTI-6b). 지금 다시 보낼 수 있을 때만 있어요. 화면은 횟수·실패 원인을 다시 계산하지 않아요
  resend: string | null
  history: SentRequestStep[]
}

export interface SentRequestsApi {
  // 그 호실에서 내가 보낸 요청과 통지 상태(요청을 연 순서)
  list(roomId: string): Promise<SentRequestBody[]>
  // 최종 실패한 문자를 다시 보내요. 응답은 새 통지 ID이고 "보내기 시작"이지 "도착"이 아니에요.
  // 같은 누름을 다시 보낼 때(연결 끊김 뒤) 같은 키를 넘겨 서버가 한 번으로 알아보게 해요(06 4-0)
  resend(
    noticeId: string,
    idempotencyKey: string,
  ): Promise<{ noticeId: string }>
}

export function createHttpSentRequests(request: HttpRequest): SentRequestsApi {
  return {
    list: (roomId) =>
      request<SentRequestBody[]>("GET", endpoints.sentRequests(roomId)),
    resend: (noticeId, idempotencyKey) =>
      request<{ noticeId: string }>("POST", endpoints.resendNotice(noticeId), {
        idempotencyKey,
      }),
  }
}
