import type { Role } from "@/data/demo"
import {
  sendAnswers,
  type Answer,
  type AnswerCard,
  type AnswerKind,
  type AnswersApi,
} from "./answers"
import { endpoints } from "./endpoints"
import { ApiError } from "./errors"
import type { HttpRequest } from "./http-client"

// HTTP 확인 카드 API.
// 목록: GET /api/me/home의 "내가 답할 것"(answers). 서버에 아직 없어(api/connected.ts 목록 밖) 지금은 빈 목록과 connected: false예요.
// 아래 모양(HomeAnswerBody)은 D와 맞추려고 제안한 칸이에요(#490). 서버가 생기면 칸 이름만 맞추고 connected.ts에 한 줄 더해요.
// 보내기: 기존 응답 API를 기록마다 정해 둔 멱등 키로 몇 개씩 동시에 보내요(sendAnswers). batch가 생기면 여기만 바꿔요.

type Side = "TENANT" | "LANDLORD"
export interface HomeAnswerBody {
  requestId: string
  kind: AnswerKind
  target: { kind: string; id: string }
  roomRecordId: string
  roomName?: string
  title: string
  detail?: string
  seenVersionNo?: number
  openedAt: string
  first: boolean
  dueAt?: string
  soloBySide?: Side
  effect?: string
  answers: Answer[]
  openInRecord?: boolean
}
interface HomeBody {
  answers?: HomeAnswerBody[]
}

const roleOf = (side?: Side): Role | undefined =>
  side === "TENANT" ? "임차인" : side === "LANDLORD" ? "임대인" : undefined

export const cardFromHome = (b: HomeAnswerBody): AnswerCard => ({
  requestId: b.requestId,
  kind: b.kind,
  targetId: b.target.id,
  roomId: b.roomRecordId,
  roomName: b.roomName,
  title: b.title,
  detail: b.detail,
  seenVersionNo: b.seenVersionNo,
  openedAt: b.openedAt,
  first: b.first,
  dueAt: b.dueAt,
  soloBy: roleOf(b.soloBySide),
  effect: b.effect,
  answers: b.answers,
  openInRecord: b.openInRecord,
})

export function createHttpAnswers(request: HttpRequest): AnswersApi {
  return {
    async list() {
      try {
        const body = await request<HomeBody>("GET", endpoints.home)
        return {
          cards: (body.answers ?? []).map(cardFromHome),
          connected: true,
        }
      } catch (e) {
        if (e instanceof ApiError && e.code === "NOT_CONNECTED")
          return { cards: [], connected: false }
        throw e
      }
    },
    send: (_s, cards, choices) =>
      sendAnswers(cards, choices, (req, idempotencyKey) =>
        request("POST", req.path, { body: req.body, idempotencyKey }),
      ),
  }
}
