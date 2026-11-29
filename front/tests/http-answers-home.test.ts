import { describe, expect, it } from "vitest"
import { cardFromHome, type HomeToAnswerBody } from "@/api/http-answers"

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
