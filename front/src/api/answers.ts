import type { Role } from "@/data/demo"
import { endpoints } from "./endpoints"
import { ApiError } from "./errors"

import type { Session } from "./types"

// 확인 카드(03 1-4 "확인 카드", 08 12장, 06 NOTI-7)가 쓰는 API: 내가 답할 요청 목록과 고른 답 보내기.
// 카드 모양, 고른 답을 어느 주소로 보낼지, 보내기(sendAnswers)가 여기 있고 화면 도우미는 lib/answer-cards에 있어요.

// 응답 요청 종류(서버 RequestKind, 05 response_request.kind와 같은 값)
export type AnswerKind =
  | "DEFECT_CONFIRM"
  | "SITUATION_CHECK"
  | "CORRECTION_CONFIRM"
  | "AMOUNT_CONFIRM"
  | "PROPOSAL"
  | "CLOSE_CONFIRM"
  | "INSPECTION_CONFIRM"
  | "RECEIPT_CONFIRM"
  | "SETTLE_FINISH"
  | "END_REQUEST"
  | "PROGRESS_CHECK"

// 고를 수 있는 답. 화면 말은 종류마다 달라요(answerLabel)
export type Answer = "ACK" | "NEED_MORE" | "DISPUTE"

// 카드 한 장 = 내가 답할 응답 요청 하나(GET /api/me/home "내가 답할 것"의 한 줄, 칸은 D와 맞추는 중)
export interface AnswerCard {
  // 응답 요청 ID. 고른 것·멱등 키·보낸 결과를 이 값으로 묶어요
  requestId: string
  // 서버가 준 응답 요청 ID(06 4-2 toAnswer.requestId). 없으면 requestId는 화면이 만든 임시 키라
  // requests/shown에는 이 값이 있는 카드만 보내요(#751)
  serverRequestId?: string
  kind: AnswerKind
  // 답할 기록(수리 건·지불·고친 내용·진행 상황·제안·송금·정산·호실). 보낼 주소를 이 값으로 만들어요
  targetId: string
  roomId: string
  roomName?: string
  // 카드 제목과 한 줄("욕실 수전 · 지불 65,000", "영수증 사진 · 11/20")
  title: string
  detail?: string
  // 본 판 번호. 보낼 때 함께 보내 그사이 바뀌었으면 VERSION_CONFLICT(06 4-0)
  seenVersionNo?: number
  // 요청이 열린 시각. 카드는 이 순서로 한 건씩 넘겨요
  openedAt: string
  // "먼저 보면 좋아요": 이 요청이 기한을 넘기면 상대에게 혼자 진행이 새로 열려요(서버의 "혼자 진행할 수 있나" 함수로 계산)
  first: boolean
  // "먼저" 칸의 기한과, 그때 혼자 진행할 수 있게 되는 측
  dueAt?: string
  soloBy?: Role
  // "정산 전까지" 칸에서 보일 내 답이 하는 일("확인해야 수리비 나누기에 들어가요")
  effect?: string
  // 고를 수 있는 답(정산 끝내기는 이견이 없어요, 06 4장 POST /api/responses/batch)
  answers: readonly Answer[]
  // 점검·여러 칸 고친 기록처럼 카드 안에서 고르지 않고 그 기록 화면을 여는 건(03 1-4 "한 건씩")
  openInRecord?: boolean
  // 답할 기록의 종류(서버 TargetKind: REPAIR_CASE·PAYMENT·PROGRESS_NOTE·INSPECTION·SETTLEMENT 등). 어느 화면에서 답할지를 이 값으로 정해요(lib/answer-cards recordRoute)
  targetKind?: string
  // [기록 화면에서 고르기]로 열 수리 건. 대상이 진행 기록(바뀐 상황 확인)이나 지불(금액 확인·지불 고친 내용)이면 그 수리 건이고, 대상 ID를 수리 건 ID로 쓰지 않아요(#510)
  recordId?: string
}

// 고른 것 하나. 멱등 키는 고를 때 정해 기기에 함께 남겨요(다시 보내도 서버가 같은 요청으로 알아봐요, 06 4-0)
export interface AnswerChoice {
  requestId: string
  answer: Answer
  reason?: string
  idempotencyKey: string
}

// 보낸 결과(기록마다 따로, 03 1-4 "보낸 뒤")
export type SendResult =
  | { requestId: string; ok: true }
  | { requestId: string; ok: false; code: string; message: string }

// 고른 답을 보낼 요청(06 4장 기존 응답 API). batch(POST /api/responses/batch)가 생기면 sendAnswers 안만 바꿔요
export interface AnswerRequest {
  path: string
  body?: unknown
}
export function answerRequest(
  card: AnswerCard,
  choice: AnswerChoice,
): AnswerRequest {
  const reason = choice.reason?.trim() || undefined
  const respond = {
    answer: choice.answer,
    reason,
    seenVersionNo: card.seenVersionNo,
  }
  const id = card.targetId
  switch (card.kind) {
    case "DEFECT_CONFIRM":
      return { path: endpoints.repairAction(id, "respond"), body: respond }
    case "CLOSE_CONFIRM":
      return choice.answer === "ACK"
        ? { path: endpoints.repairAction(id, "confirm-close") }
        : { path: endpoints.repairAction(id, "not-yet"), body: { reason } }
    case "SITUATION_CHECK":
      return {
        path: endpoints.progressNoteRespond(id),
        body: { answer: choice.answer, reason },
      }
    case "CORRECTION_CONFIRM":
      return { path: endpoints.correctionAction(id, "respond"), body: respond }
    case "AMOUNT_CONFIRM":
      return { path: endpoints.paymentAction(id, "respond"), body: respond }
    case "PROPOSAL":
      return choice.answer === "ACK"
        ? { path: endpoints.proposalAction(id, "agree") }
        : { path: endpoints.proposalAction(id, "dispute"), body: { reason } }
    case "RECEIPT_CONFIRM":
      return { path: endpoints.transferRespond(id), body: respond }
    case "SETTLE_FINISH":
      return choice.answer === "ACK"
        ? {
            path: endpoints.settlementAction(id, "finish/confirm"),
            body: { seenVersionNo: card.seenVersionNo },
          }
        : {
            path: endpoints.settlementAction(id, "finish/not-yet"),
            body: { reason },
          }
    case "END_REQUEST":
      return choice.answer === "ACK"
        ? { path: endpoints.moveOutAnswer(id, "confirm") }
        : { path: endpoints.moveOutAnswer(id, "reject"), body: { reason } }
    case "INSPECTION_CONFIRM":
    case "PROGRESS_CHECK":
      // 점검은 항목마다, 진행 상황은 글로 답해서 카드 안에서 보내지 않아요(그 기록 화면에서)
      throw new Error(`카드 안에서 보내지 않는 요청이에요: ${card.kind}`)
  }
}

// 요청 하나를 보내는 함수(정해 둔 멱등 키를 붙여 POST)
export type PostAnswer = (
  req: AnswerRequest,
  idempotencyKey: string,
  card: AnswerCard,
  choice: AnswerChoice,
) => Promise<unknown>

// 한 번에 보내는 수. 같은 호실 요청은 서버가 호실 잠금으로 차례로 처리해 동시에 보내도 결과가 꼬이지 않아요
export const SEND_CONCURRENCY = 4

const failure = (requestId: string, e: unknown): SendResult => {
  if (e instanceof ApiError)
    return {
      requestId,
      ok: false,
      code: e.code ?? `HTTP_${e.status}`,
      message: e.message,
    }
  return {
    requestId,
    ok: false,
    code: "UNKNOWN",
    message: "보내지 못했어요. 잠시 뒤 다시 시도해 주세요.",
  }
}

// 고른 것을 보내요. 기록마다 따로 처리하고(03 1-4 "보낸 뒤") 결과는 고른 순서대로 돌려줘요.
// 지금은 기존 응답 API를 몇 개씩 동시에 보내고, batch가 생기면 이 함수 안만 바꿔요(#490)
export async function sendAnswers(
  cards: readonly AnswerCard[],
  choices: readonly AnswerChoice[],
  post: PostAnswer,
  concurrency = SEND_CONCURRENCY,
): Promise<SendResult[]> {
  const byId = new Map(cards.map((c) => [c.requestId, c]))
  const results: SendResult[] = new Array(choices.length)
  let next = 0
  const worker = async () => {
    while (next < choices.length) {
      const i = next++
      const choice = choices[i]
      const card = byId.get(choice.requestId)
      if (!card) {
        results[i] = {
          requestId: choice.requestId,
          ok: false,
          code: "CLOSED",
          message: "이미 답했거나 닫힌 확인이에요.",
        }
        continue
      }
      try {
        await post(
          answerRequest(card, choice),
          choice.idempotencyKey,
          card,
          choice,
        )
        results[i] = { requestId: choice.requestId, ok: true }
      } catch (e) {
        results[i] = failure(choice.requestId, e)
      }
    }
  }
  await Promise.all(
    Array.from(
      { length: Math.max(1, Math.min(concurrency, choices.length)) },
      worker,
    ),
  )
  return results
}

// 홈 "수리비 정리가 남은 수리 건" 한 줄(06 4-2 moneyLeft, MONEY-5a·5b, #369). 판단은 서버(C 창구)가 하고 화면은 다시 계산하지 않아요.
// transfer는 AMOUNT_GAP일 때만 있어요(합의 전 금액은 보이지 않음)
export type MoneyLeftReason =
  "UNDECIDED" | "WAITING_AGREEMENT" | "DISPUTED" | "AMOUNT_GAP"
export interface HomeMoneyLine {
  roomId: string
  repairCaseId: string
  reason: MoneyLeftReason
  transfer: { from: Role; to: Role; amount: number } | null
}

// 확인 카드 API. 뒤에는 HTTP(api/http-answers.ts)가 들어가요
export interface HomeStaleRepair {
  roomRecordId: string
  repairCaseId: string
  title: string
  partName: string
  reason: "IN_PROGRESS" | "NEED_MORE"
  lastActionAt: string
}

export interface AnswersApi {
  // 내가 답할 것(GET /api/me/home "내가 답할 것"). connected가 거짓이면 서버에 아직 없어 빈 목록이에요.
  // stale·moneyLeft는 같은 응답의 오래 멈춘 건·수리비 정리가 남은 건이에요(없는 구현은 주지 않음)
  list(s: Session): Promise<{
    cards: AnswerCard[]
    connected: boolean
    stale?: HomeStaleRepair[]
    moneyLeft?: HomeMoneyLine[]
  }>
  // 고른 것을 보내요(기록마다 따로, 결과는 고른 순서대로)
  send(
    s: Session,
    cards: readonly AnswerCard[],
    choices: readonly AnswerChoice[],
  ): Promise<SendResult[]>
}
