import { expect, test } from "vitest"
import { settlementItemLine } from "../src/lib/settlement-item-line"
import { settlementItemFromBody } from "../src/api/http-settlement-view"
import type { SettlementItemBody } from "../src/api/http-settlement-view"

// F-18: 합의된 정산 항목은 서버가 waiting·last를 비워 줘요. 회차·제안한 측을 지어내지 않아요
const agreed = {
  id: "i-1",
  source: "MANUAL",
  repairCaseId: null,
  category: "벽 도배",
  status: "AGREED",
  createdAt: "2026-11-28T00:00:00Z",
  agreed: { direction: "DEDUCT", amount: 100_000, reason: "도배" },
  waiting: null,
  last: null,
  availableActions: [],
} as unknown as SettlementItemBody

test("합의된 항목은 1회도 보는 사람 쪽도 지어내지 않아요", () => {
  for (const side of ["TENANT", "LANDLORD"] as const) {
    const s = settlementItemFromBody("r1", agreed, side)
    expect(s.proposerUnknown).toBe(true)
    expect(settlementItemLine(s)).toBe("현재 제안 · 도배")
  }
})

test("서버가 제안한 측과 회차를 주면 그대로 보여요", () => {
  const waiting = {
    ...agreed,
    status: "PENDING",
    agreed: null,
    waiting: {
      proposalId: "p-1",
      exclude: false,
      terms: { direction: "DEDUCT", amount: 120_000, reason: "퇴거 월" },
      proposedBySide: "LANDLORD",
      proposedAt: "2026-11-28T00:00:00Z",
      availableActions: [],
    },
  } as unknown as SettlementItemBody
  const s = settlementItemFromBody("r1", waiting, "TENANT")
  expect(s.proposerUnknown).toBeUndefined()
  expect(settlementItemLine({ ...s, round: 2 })).toBe(
    "현재 제안 2회 · 집주인 쪽 · 퇴거 월",
  )
})
