import { describe, expect, it } from "vitest"
import { cardFromHome, type HomeToAnswerBody } from "@/api/http-answers"
import { recordRoute } from "@/lib/answer-cards"

// 홈 "내가 답할 것" 줄 → 카드(06 4-2 GET /api/me/home, #510)
const line = (over: Partial<HomeToAnswerBody>): HomeToAnswerBody => ({
  roomRecordId: "room-1",
  kind: "DEFECT_CONFIRM",
  target: { kind: "REPAIR_CASE", id: "case-1" },
  status: "WAITING",
  openedAt: "2026-11-30T00:00:00Z",
  dueAt: null,
  ...over,
})

describe("cardFromHome", () => {
  it("바뀐 상황 확인은 답할 대상(진행 기록)과 열 기록(상위 수리 건)을 나눠 가져요", () => {
    const card = cardFromHome(
      line({
        kind: "SITUATION_CHECK",
        target: { kind: "PROGRESS_NOTE", id: "note-1" },
        parent: { kind: "REPAIR_CASE", id: "case-9" },
      }),
      new Map(),
    )
    expect(card.targetId).toBe("note-1")
    expect(card.recordId).toBe("case-9")
    expect(card.openInRecord).toBe(true)
  })

  it("상위 기록이 없으면 열 기록도 없어요(진행 기록 ID를 수리 건으로 쓰지 않아요)", () => {
    const card = cardFromHome(
      line({
        kind: "SITUATION_CHECK",
        target: { kind: "PROGRESS_NOTE", id: "note-1" },
        parent: null,
      }),
      new Map(),
    )
    expect(card.recordId).toBeUndefined()
  })
})

// 홈 카드 [기록 화면에서 고르기] → 그 요청에 답하는 화면(#510). 종류 11개와 실제 대상 종류를 모두 본다
describe("recordRoute", () => {
  const to = (over: Partial<HomeToAnswerBody>) =>
    recordRoute(cardFromHome(line(over), new Map()))
  const caseParent = { kind: "REPAIR_CASE", id: "case-9" }

  it.each([
    [
      "DEFECT_CONFIRM",
      { kind: "REPAIR_CASE", id: "case-1" },
      null,
      { page: "detail", repairId: "case-1" },
    ],
    [
      "CLOSE_CONFIRM",
      { kind: "REPAIR_CASE", id: "case-1" },
      null,
      { page: "detail", repairId: "case-1" },
    ],
    [
      "PROGRESS_CHECK",
      { kind: "REPAIR_CASE", id: "case-1" },
      null,
      { page: "detail", repairId: "case-1" },
    ],
    [
      "SITUATION_CHECK",
      { kind: "PROGRESS_NOTE", id: "note-1" },
      caseParent,
      { page: "detail", repairId: "case-9" },
    ],
    [
      "AMOUNT_CONFIRM",
      { kind: "PAYMENT", id: "pay-1" },
      caseParent,
      { page: "detail", repairId: "case-9" },
    ],
    [
      "CORRECTION_CONFIRM",
      { kind: "PAYMENT", id: "pay-1" },
      caseParent,
      { page: "detail", repairId: "case-9" },
    ],
    [
      "CORRECTION_CONFIRM",
      { kind: "REPAIR_CASE", id: "case-1" },
      null,
      { page: "detail", repairId: "case-1" },
    ],
    [
      "CORRECTION_CONFIRM",
      { kind: "INSPECTION_ITEM", id: "item-1" },
      null,
      { page: "inspection" },
    ],
    [
      "CORRECTION_CONFIRM",
      { kind: "SETTLEMENT_TRANSFER", id: "tr-1" },
      null,
      { page: "checkout" },
    ],
    [
      "CORRECTION_CONFIRM",
      { kind: "ROOM_RECORD", id: "room-1" },
      null,
      { page: "timeline" },
    ],
    [
      "PROPOSAL",
      { kind: "REPAIR_CASE", id: "case-1" },
      null,
      { page: "detail", repairId: "case-1" },
    ],
    [
      "PROPOSAL",
      { kind: "SETTLEMENT_ITEM", id: "si-1" },
      null,
      { page: "checkout" },
    ],
    [
      "PROPOSAL",
      { kind: "SETTLEMENT", id: "st-1" },
      null,
      { page: "checkout" },
    ],
    [
      "INSPECTION_CONFIRM",
      { kind: "INSPECTION", id: "ins-1" },
      null,
      { page: "inspection" },
    ],
    [
      "RECEIPT_CONFIRM",
      { kind: "SETTLEMENT_TRANSFER", id: "tr-1" },
      null,
      { page: "checkout" },
    ],
    [
      "SETTLE_FINISH",
      { kind: "SETTLEMENT", id: "st-1" },
      null,
      { page: "checkout" },
    ],
    [
      "END_REQUEST",
      { kind: "ROOM_RECORD", id: "room-1" },
      null,
      { page: "home" },
    ],
  ] as const)("%s · %o → 답하는 화면", (kind, target, parent, expected) => {
    expect(to({ kind, target, parent })).toEqual(expected)
  })

  it("상위 수리 건을 못 받은 진행 기록·지불은 대상 ID를 수리 건으로 쓰지 않고 경과로 가요", () => {
    expect(
      to({
        kind: "AMOUNT_CONFIRM",
        target: { kind: "PAYMENT", id: "pay-1" },
        parent: null,
      }),
    ).toEqual({ page: "timeline" })
  })
})
