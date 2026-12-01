import { expect, test } from "vitest"
import { ApiError } from "../src/api/errors"
import {
  answerRequest,
  sendAnswers,
  type AnswerCard,
  type AnswerChoice,
  type AnswerRequest,
} from "../src/api/answers"
import {
  answerLabel,
  cardOrder,
  failureText,
  hoursLeft,
  needsReason,
  splitColumns,
  summaryCounts,
} from "../src/lib/answer-cards"

// 확인 카드의 화면 없는 부분(03 1-4 "확인 카드", 06 NOTI-7c, #490)
const card = (over: Partial<AnswerCard> = {}): AnswerCard => ({
  requestId: "r1",
  kind: "DEFECT_CONFIRM",
  targetId: "case-1",
  roomId: "room-1",
  title: "욕실 수전 · 하자",
  seenVersionNo: 2,
  openedAt: "2026-11-20T00:00:00Z",
  first: false,
  answers: ["ACK", "NEED_MORE", "DISPUTE"],
  ...over,
})
const choice = (over: Partial<AnswerChoice> = {}): AnswerChoice => ({
  requestId: "r1",
  answer: "ACK",
  idempotencyKey: "key-1",
  ...over,
})

// ---- 두 칸 ----

test("기한을 넘기면 상대가 혼자 진행할 수 있는 요청만 '먼저' 칸이고 나머지는 '정산 전까지' 칸이다", () => {
  // NOTI-7c: 다섯 개 중 하나만 "먼저 보면 좋아요"
  const cards = [
    card({ requestId: "a", openedAt: "2026-11-21T00:00:00Z" }),
    card({ requestId: "b", openedAt: "2026-11-22T00:00:00Z", first: true }),
    card({ requestId: "c", openedAt: "2026-11-20T00:00:00Z" }),
    card({ requestId: "d", openedAt: "2026-11-23T00:00:00Z" }),
    card({ requestId: "e", openedAt: "2026-11-19T00:00:00Z" }),
  ]
  const { first, later } = splitColumns(cards)
  expect(first.map((c) => c.requestId)).toEqual(["b"])
  expect(later.map((c) => c.requestId)).toEqual(["e", "c", "a", "d"])
})

test("같은 시각에 열린 요청은 요청 ID가 아니라 종류 이름 → 대상 ID 순이다(06 4-2 홈 순서, #756)", () => {
  const at = "2026-11-20T00:00:00Z"
  const cards = [
    card({
      requestId: "0000",
      kind: "PROPOSAL",
      targetId: "p-1",
      openedAt: at,
    }),
    card({
      requestId: "ffff",
      kind: "AMOUNT_CONFIRM",
      targetId: "pay-2",
      openedAt: at,
    }),
    card({
      requestId: "1111",
      kind: "AMOUNT_CONFIRM",
      targetId: "pay-9",
      openedAt: at,
    }),
  ]
  expect(splitColumns(cards).later.map((c) => c.requestId)).toEqual([
    "ffff",
    "1111",
    "0000",
  ])
})

test("한 건씩 넘기는 순서는 '먼저' 칸부터, 칸 안은 열린 순서다", () => {
  const cards = [
    card({ requestId: "late", openedAt: "2026-11-19T00:00:00Z" }),
    card({
      requestId: "first2",
      openedAt: "2026-11-22T00:00:00Z",
      first: true,
    }),
    card({
      requestId: "first1",
      openedAt: "2026-11-21T00:00:00Z",
      first: true,
    }),
  ]
  expect(cardOrder(cards).map((c) => c.requestId)).toEqual([
    "first1",
    "first2",
    "late",
  ])
})

test("요약은 답마다 센다", () => {
  expect(
    summaryCounts([
      choice({ requestId: "a" }),
      choice({ requestId: "b" }),
      choice({ requestId: "c", answer: "NEED_MORE" }),
      choice({ requestId: "d", answer: "DISPUTE" }),
    ]),
  ).toEqual({ ack: 2, needMore: 1, dispute: 1 })
})

test("남은 시간은 시간 단위이고 기한이 지났으면 없다", () => {
  const now = Date.parse("2026-11-29T00:00:00Z")
  expect(hoursLeft("2026-11-29T14:30:00Z", now)).toBe(14)
  expect(hoursLeft("2026-11-29T00:10:00Z", now)).toBe(1)
  expect(hoursLeft("2026-11-28T23:00:00Z", now)).toBeUndefined()
  expect(hoursLeft(undefined, now)).toBeUndefined()
})

// ---- 화면 말과 사유 ----

test("답의 화면 말은 종류마다 다르다", () => {
  expect(answerLabel(card(), "ACK")).toBe("맞아요")
  expect(answerLabel(card({ kind: "PROPOSAL" }), "DISPUTE")).toBe(
    "아니에요 · 다른 안",
  )
  expect(answerLabel(card({ kind: "SETTLE_FINISH" }), "NEED_MORE")).toBe(
    "아직 안 끝났어요",
  )
})

test("맞아요 말고는 사유가 필요하다", () => {
  expect(needsReason("ACK")).toBe(false)
  expect(needsReason("NEED_MORE")).toBe(true)
  expect(needsReason("DISPUTE")).toBe(true)
})

// ---- 보낼 요청 ----

test("하자 확인은 수리 건 respond에 답·사유·본 판 번호를 보낸다", () => {
  expect(
    answerRequest(
      card(),
      choice({ answer: "DISPUTE", reason: " 사실과 달라요 " }),
    ),
  ).toEqual({
    path: "/api/repair-cases/case-1/respond",
    body: { answer: "DISPUTE", reason: "사실과 달라요", seenVersionNo: 2 },
  })
})

test("종료 확인은 맞아요면 confirm-close, 아니면 not-yet에 사유를 보낸다", () => {
  const close = card({ kind: "CLOSE_CONFIRM", answers: ["ACK", "NEED_MORE"] })
  expect(answerRequest(close, choice())).toEqual({
    path: "/api/repair-cases/case-1/confirm-close",
  })
  expect(
    answerRequest(close, choice({ answer: "NEED_MORE", reason: "물이 새요" })),
  ).toEqual({
    path: "/api/repair-cases/case-1/not-yet",
    body: { reason: "물이 새요" },
  })
})

test("정산 끝내기는 맞아요면 본 정산 번호로 확인, 아니면 아직 안 끝났어요다", () => {
  const finish = card({
    kind: "SETTLE_FINISH",
    targetId: "set-1",
    seenVersionNo: 7,
    answers: ["ACK", "NEED_MORE"],
  })
  expect(answerRequest(finish, choice())).toEqual({
    path: "/api/settlements/set-1/finish/confirm",
    body: { seenVersionNo: 7 },
  })
  expect(
    answerRequest(finish, choice({ answer: "NEED_MORE", reason: "송금 전" })),
  ).toEqual({
    path: "/api/settlements/set-1/finish/not-yet",
    body: { reason: "송금 전" },
  })
})

test("돈 제안은 동의면 agree, 아니면 dispute에 사유를 보낸다", () => {
  const proposal = card({
    kind: "PROPOSAL",
    targetId: "p-1",
    answers: ["ACK", "DISPUTE"],
  })
  expect(answerRequest(proposal, choice()).path).toBe(
    "/api/proposals/p-1/agree",
  )
  expect(
    answerRequest(proposal, choice({ answer: "DISPUTE", reason: "반반" })),
  ).toEqual({
    path: "/api/proposals/p-1/dispute",
    body: { reason: "반반" },
  })
})

test("점검 확인은 카드 안에서 보내지 않는다", () => {
  expect(() =>
    answerRequest(
      card({ kind: "INSPECTION_CONFIRM", openInRecord: true }),
      choice(),
    ),
  ).toThrow()
})

// ---- 보내기 ----

const cards = [
  card({ requestId: "a", targetId: "case-a" }),
  card({ requestId: "b", targetId: "case-b" }),
  card({ requestId: "c", targetId: "case-c" }),
]

test("기록마다 정해 둔 멱등 키로 보내고 결과를 고른 순서대로 돌려준다", async () => {
  const sent: { path: string; key: string }[] = []
  const results = await sendAnswers(
    cards,
    [
      choice({ requestId: "c", idempotencyKey: "kc" }),
      choice({ requestId: "a", idempotencyKey: "ka" }),
    ],
    async (req: AnswerRequest, key) => {
      sent.push({ path: req.path, key })
    },
  )
  expect(results).toEqual([
    { requestId: "c", ok: true },
    { requestId: "a", ok: true },
  ])
  expect(sent).toEqual(
    expect.arrayContaining([
      { path: "/api/repair-cases/case-c/respond", key: "kc" },
      { path: "/api/repair-cases/case-a/respond", key: "ka" },
    ]),
  )
})

test("한 건이 실패해도 나머지는 따로 보내고 실패만 돌아온다", async () => {
  const results = await sendAnswers(
    cards,
    cards.map((c) =>
      choice({ requestId: c.requestId, idempotencyKey: c.requestId }),
    ),
    async (req) => {
      if (req.path.includes("case-b"))
        throw new ApiError({
          status: 409,
          code: "VERSION_CONFLICT",
          detail: "바뀜",
        })
    },
  )
  expect(results.map((r) => r.ok)).toEqual([true, false, true])
  const failed = results[1]
  expect(failed.ok === false && failureText(failed)).toBe(
    "내용이 바뀌어 보내지 못했어요",
  )
})

test("지금 카드에 없는 요청은 보내지 않고 닫혔다고 돌려준다", async () => {
  let calls = 0
  const results = await sendAnswers(
    cards,
    [choice({ requestId: "gone" })],
    async () => {
      calls++
    },
  )
  expect(calls).toBe(0)
  expect(results).toEqual([
    expect.objectContaining({ requestId: "gone", ok: false, code: "CLOSED" }),
  ])
})

test("한 번에 정한 수까지만 동시에 보낸다", async () => {
  const many = Array.from({ length: 10 }, (_, i) =>
    card({ requestId: `r${i}`, targetId: `case-${i}` }),
  )
  let running = 0
  let peak = 0
  await sendAnswers(
    many,
    many.map((c) =>
      choice({ requestId: c.requestId, idempotencyKey: c.requestId }),
    ),
    async () => {
      running++
      peak = Math.max(peak, running)
      await new Promise((r) => setTimeout(r, 5))
      running--
    },
    3,
  )
  expect(peak).toBe(3)
})
