import { endpoints } from "./endpoints"
import type { HttpRequest } from "./http-client"
import type { Session } from "./types"

// 보낸 쪽 통지 상태 한 줄(06 4-9 GET /api/rooms/{id}/sent-requests, NOTI-4, 03 K "보낸 사람에게", #536).
// 화면은 서버가 정한 한 줄(line)과 다시 보내기 대상(resend)만 그려요. 횟수·실패 원인·자격을 화면에서 다시 계산하지 않아요(#673)

// 서버가 정한 한 줄. 취소한 문자는 줄을 정하지 않아 없을 수 있어요(null)
export type NoticeLine =
  "SOON" | "LATER" | "SENT" | "DELIVERED" | "VIEWED" | "FAILED" | "IN_APP"

export interface SentRequestStep {
  kind: string
  channel: "SMS" | "IN_APP"
  status: string
  requestedAt: string | null
  sentAt: string | null
  deliveredAt: string | null
  viewedAt: string | null
  failedAt: string | null
  cancelledAt: string | null
}

export interface SentRequest {
  requestId: string
  kind: string
  target: { kind: string; id: string }
  status: string
  line: NoticeLine | null
  renotified: boolean
  remainingUntil: string | null
  remainingEstimated: boolean
  // [다시 보내기]를 띄울 통지 ID. 있을 때만 버튼을 보여요
  resend: string | null
  history: SentRequestStep[]
}

export interface SentRequestsApi {
  // GET /api/rooms/{id}/sent-requests — 내가 보낸 확인 요청의 상태 한 줄
  list(s: Session, roomId: string): Promise<SentRequest[]>
  // POST /api/notices/{id}/resend — 같은 누름의 다시 시도는 같은 멱등 키로 보내요
  resend(
    s: Session,
    noticeId: string,
    idempotencyKey: string,
  ): Promise<{ noticeId: string }>
}

// 03 K "보낸 사람에게" 한 줄 문구. "발송 성공"·"다시 보냈어요"라는 말은 쓰지 않아요(받았다는 오해, 다시 보낸 직후는 "곧 보낼게요")
const LINE_TEXT: Record<NoticeLine, string> = {
  SOON: "곧 보낼게요",
  LATER: "내일 아침에 보낼게요",
  SENT: "보냈어요 · 받았는지 확인 중",
  DELIVERED: "받았어요",
  VIEWED: "열어 봤어요",
  FAILED: "문자가 가지 않았어요",
  IN_APP: "서비스 안 알림으로 알렸어요",
}

// 재통지면 "다시 알렸어요 · …". 줄이 없으면(모두 보내기 전 취소) 빈 값
export function lineText(item: Pick<SentRequest, "line" | "renotified">) {
  if (!item.line) return undefined
  const text = LINE_TEXT[item.line]
  return item.renotified ? `다시 알렸어요 · ${text}` : text
}

// 보냈지만 아직 닿지 않았으면 남은 시간 대신 이 말(NOTI-4b)
export const SENT_NOTE = "받으면 그때부터 72시간을 세요"

// 다시 보내기 오류 문구(06 4-9 오류 표). 그 밖은 서버 문구
export const RESEND_USED_TEXT = "이 문자는 더 다시 보낼 수 없어요"

export function createHttpSentRequests(request: HttpRequest): SentRequestsApi {
  return {
    list(_s, roomId) {
      return request<SentRequest[]>("GET", endpoints.sentRequests(roomId))
    },
    resend(_s, noticeId, idempotencyKey) {
      return request<{ noticeId: string }>("POST", endpoints.resend(noticeId), {
        idempotencyKey,
      })
    },
  }
}

// 목업에는 보낸 문자 줄이 없어 빈 목록이에요. 다시 보내기는 새 통지 ID만 돌려줘요
export function createMockSentRequests(): SentRequestsApi {
  return {
    async list() {
      return []
    },
    async resend() {
      return { noticeId: crypto.randomUUID() }
    },
  }
}
