import type { Role } from "@/data/demo"
import {
  sendAnswers,
  type AnswerCard,
  type AnswerKind,
  type AnswersApi,
  type HomeMoneyLine,
  type HomeStaleRepair,
  type MoneyLeftReason,
} from "./answers"
import { endpoints } from "./endpoints"
import { ApiError } from "./errors"
import type { HttpRequest } from "./http-client"

// HTTP 확인 카드 API.
// 목록: GET /api/me/home의 "내가 답할 것"(toAnswer, 06 4-2, #369·#370 B-3). 1단계에는 대상 제목·판 번호·답 선택지가 없어요.
// 그래서 카드는 종류 이름과 호실 별칭만 보이고, 카드 안에서 고르지 않고 그 기록 화면을 열어요(openInRecord).
// 답은 기록 화면의 기존 응답 API로 해요. 여러 건을 한 번에 보내는 batch는 정해지지 않아(Q5) 쓰지 않아요.
// 보내기(send)는 카드 안에서 고른 것만 보내므로, 1단계 카드로는 불리지 않아요.

// GET /api/me/home의 toAnswer 한 줄(백엔드 HomeAnswer)
export interface HomeToAnswerBody {
  // 응답 요청 ID(06 4-2, D가 더함). 이 칸 전의 서버는 보내지 않아요
  requestId?: string
  roomRecordId: string
  kind: AnswerKind
  target: { kind: string; id: string }
  // 대상이 속한 수리 건(대상이 진행 기록·지불일 때, 그 밖에는 null, #510)
  parent?: { kind: string; id: string } | null
  status: "WAITING" | "UNCONFIRMED"
  openedAt: string
  dueAt: string | null
}
interface HomeRoomBody {
  id: string
  alias: string | null
}
// GET /api/me/home의 moneyLeft 한 줄(백엔드 HomeMoney, #769)
export interface HomeMoneyBody {
  roomRecordId: string
  repairCaseId: string
  reason: MoneyLeftReason
  transfer: {
    fromSide: "TENANT" | "LANDLORD"
    toSide: "TENANT" | "LANDLORD"
    amount: number
  } | null
}
interface HomeBody {
  toAnswer?: HomeToAnswerBody[]
  stale?: HomeStaleRepair[]
  moneyLeft?: HomeMoneyBody[]
  rooms?: { items?: HomeRoomBody[] }
}

// 요청 종류의 카드 제목. 수리 목록의 '내 차례 · ○○'(http-repair-view)와 같은 말을 써요
const KIND_TITLE: Record<AnswerKind, string> = {
  DEFECT_CONFIRM: "하자 확인",
  CLOSE_CONFIRM: "종료 확인",
  SITUATION_CHECK: "바뀐 상황 확인",
  PROGRESS_CHECK: "진행 상황 답하기",
  CORRECTION_CONFIRM: "고친 내용 확인",
  PROPOSAL: "비용 제안 응답",
  AMOUNT_CONFIRM: "금액 확인",
  // 입주·퇴거 점검 모두 같은 종류이고 요청 줄에는 어느 점검인지 없어서 "점검 확인"이라고만 해요(F-14)
  INSPECTION_CONFIRM: "점검 확인",
  RECEIPT_CONFIRM: "받은 돈 확인",
  SETTLE_FINISH: "정산 끝내기 확인",
  END_REQUEST: "거주 종료 확인",
}

export const cardFromHome = (
  b: HomeToAnswerBody,
  roomNames: ReadonlyMap<string, string>,
): AnswerCard => ({
  // 줄에 응답 요청 ID가 없으면(그 칸 전의 서버) 종류·대상·열린 시각으로 카드를 구분해요(기다림과 미확인이 같은 대상에 함께 있어도 겹치지 않게)
  requestId:
    b.requestId ?? `${b.kind}:${b.target.kind}:${b.target.id}:${b.openedAt}`,
  serverRequestId: b.requestId,
  kind: b.kind,
  targetId: b.target.id,
  targetKind: b.target.kind,
  recordId: b.parent?.kind === "REPAIR_CASE" ? b.parent.id : undefined,
  roomId: b.roomRecordId,
  roomName: roomNames.get(b.roomRecordId),
  title: KIND_TITLE[b.kind] ?? "확인할 일",
  // 미확인이어도 정산을 마치기 전까지는 늦게 답할 수 있어요(03 1-1). 탓하는 말 없이 사실만 보여요.
  // 거주 종료 요청은 미확인 뒤 거주 종료가 적용될 수 있어(03 A "이사함 기록") 늦은 답을 약속하지 않아요
  detail:
    b.status !== "UNCONFIRMED"
      ? undefined
      : b.kind === "END_REQUEST"
        ? "확인 기한이 지났어요"
        : "확인 기한이 지났어요. 지금도 답할 수 있어요",
  openedAt: b.openedAt,
  // "먼저 보면 좋아요"는 서버의 혼자 진행 판단이 필요해 1단계에서는 보이지 않아요
  first: false,
  dueAt: b.dueAt ?? undefined,
  answers: [],
  openInRecord: true,
})

const sideRole = (side: "TENANT" | "LANDLORD"): Role =>
  side === "TENANT" ? "임차인" : "임대인"

// 금액은 서버가 준 AMOUNT_GAP의 transfer만 옮겨요. 다른 이유에 금액을 만들지 않아요
export const moneyFromHome = (b: HomeMoneyBody): HomeMoneyLine => ({
  roomId: b.roomRecordId,
  repairCaseId: b.repairCaseId,
  reason: b.reason,
  transfer:
    b.reason === "AMOUNT_GAP" && b.transfer
      ? {
          from: sideRole(b.transfer.fromSide),
          to: sideRole(b.transfer.toSide),
          amount: b.transfer.amount,
        }
      : null,
})

export function createHttpAnswers(request: HttpRequest): AnswersApi {
  return {
    async list() {
      try {
        const body = await request<HomeBody>("GET", endpoints.home)
        const roomNames = new Map(
          (body.rooms?.items ?? [])
            .filter((r) => r.alias)
            .map((r) => [r.id, r.alias as string] as const),
        )
        return {
          cards: (body.toAnswer ?? []).map((b) => cardFromHome(b, roomNames)),
          connected: true,
          ...(body.stale ? { stale: body.stale } : {}),
          moneyLeft: (body.moneyLeft ?? []).map(moneyFromHome),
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
