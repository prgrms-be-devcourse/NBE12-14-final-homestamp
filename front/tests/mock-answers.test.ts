import { expect, test } from "vitest"
import { createMockStore } from "../src/api/mock/store"
import { createSampleSeed } from "../src/api/mock/dev-seed"
import { createMockRepairCases } from "../src/api/mock/repair-cases"
import { createMockAnswers, mockCards } from "../src/api/mock/answers"
import type { AnswerCard, AnswerChoice } from "../src/api/answers"
import { sideOf } from "../src/lib/workflows"

// 목업 확인 카드(#490): 지불·고친 내용·부담 제안도 카드로 만들고, 고른 답은 규칙을 거쳐 남겨요
const tenant = { accountId: "dev-tenant" }

function setup() {
  const store = createMockStore(createSampleSeed)
  const d = store.getState()
  const repair = d.repairs.find((r) => {
    const room = d.rooms.find((x) => x.id === r.roomId)
    return r.status === "처리 중" && !r.hidden && sideOf(room, tenant.accountId)
  })!
  const at = "2026-11-20T00:00:00Z"
  store.setState((s) => ({
    ...s,
    repairs: s.repairs.map((r) =>
      r.id === repair.id
        ? {
            ...r,
            payments: [
              {
                id: "pay-1",
                by: "임대인",
                amount: 65000,
                confirmed: false,
                at,
              },
            ],
            corrections: [
              {
                id: "fix-1",
                by: "임대인",
                field: "제목",
                from: r.title,
                to: "욕실 수전 누수",
                reason: "제목이 달라서요",
                at,
                status: "확인 대기",
              },
            ],
            proposal: {
              by: "임대인",
              amount: 0,
              payer: "임대인",
              status: "합의 대기",
              at,
            },
          }
        : r,
    ),
  }))
  const repairCases = createMockRepairCases(store)
  return {
    store,
    api: createMockAnswers(store, repairCases),
    repairId: repair.id,
  }
}
const pick = (cards: AnswerCard[], kind: AnswerCard["kind"]) =>
  cards.find((c) => c.kind === kind)!
const choice = (
  c: AnswerCard,
  answer: AnswerChoice["answer"],
  reason?: string,
): AnswerChoice => ({
  requestId: c.requestId,
  answer,
  reason,
  idempotencyKey: `key-${c.requestId}`,
})

test("지불 금액·고친 내용·부담 제안 확인도 카드로 만든다", () => {
  const { store } = setup()
  const kinds = mockCards(store, tenant).map((c) => c.kind)
  expect(kinds).toEqual(
    expect.arrayContaining([
      "AMOUNT_CONFIRM",
      "CORRECTION_CONFIRM",
      "PROPOSAL",
    ]),
  )
  const amount = pick(mockCards(store, tenant), "AMOUNT_CONFIRM")
  expect(amount.title).toContain("지불 65,000")
  expect(amount.answers).toEqual(["ACK", "NEED_MORE", "DISPUTE"])
})

test("고른 답을 보내면 규칙대로 남고 그 카드는 목록에서 빠진다", async () => {
  const { store, api, repairId } = setup()
  const cards = mockCards(store, tenant)
  const amount = pick(cards, "AMOUNT_CONFIRM")
  const fix = pick(cards, "CORRECTION_CONFIRM")
  const proposal = pick(cards, "PROPOSAL")
  const results = await api.send(tenant, cards, [
    choice(amount, "ACK"),
    choice(fix, "DISPUTE", "원래 제목이 맞아요"),
    choice(proposal, "ACK"),
  ])
  expect(results.every((r) => r.ok)).toBe(true)
  const r = store.getState().repairs.find((x) => x.id === repairId)!
  expect(r.payments![0].confirmed).toBe(true)
  expect(r.corrections![0].status).toBe("거절")
  expect(r.proposal!.status).toBe("비용 없음")
  const left = mockCards(store, tenant).map((c) => c.requestId)
  expect(left).not.toContain(amount.requestId)
  expect(left).not.toContain(fix.requestId)
  expect(left).not.toContain(proposal.requestId)
})

test("그사이 지불이 바뀌었으면 VERSION_CONFLICT로 그 건만 돌려준다", async () => {
  const { store, api, repairId } = setup()
  const cards = mockCards(store, tenant)
  const amount = pick(cards, "AMOUNT_CONFIRM")
  const proposal = pick(cards, "PROPOSAL")
  store.setState((s) => ({
    ...s,
    repairs: s.repairs.map((r) =>
      r.id === repairId
        ? { ...r, payments: r.payments!.map((p) => ({ ...p, version: 2 })) }
        : r,
    ),
  }))
  const [a, p] = await api.send(tenant, cards, [
    choice(amount, "ACK"),
    choice(proposal, "ACK"),
  ])
  expect(a).toMatchObject({ ok: false, code: "VERSION_CONFLICT" })
  expect(p.ok).toBe(true)
})
