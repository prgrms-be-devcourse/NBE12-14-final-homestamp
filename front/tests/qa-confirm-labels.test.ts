import { expect, test } from "vitest"
import { needsFinalConfirm } from "../src/lib/final-confirm"
import { cardFromHome } from "../src/api/http-answers"
import { noticeTitle } from "../src/api/http-notifications"

// F-13: 퇴거 점검 마침은 점검 화면 창 하나로만 묻고, 다른 되돌릴 수 없는 기록은 공통 창을 그대로 띄워요
test("퇴거 점검 마침은 공통 확인 창을 다시 띄우지 않아요", () => {
  expect(needsFinalConfirm("퇴거 점검 마침 · 거주 종료")).toBe(false)
  expect(needsFinalConfirm("퇴거 점검 마침 · 거주 종료 요청")).toBe(false)
  expect(needsFinalConfirm("이사했어요 · 거주 종료")).toBe(true)
  expect(needsFinalConfirm("이사함 · 거주 종료")).toBe(true)
  expect(needsFinalConfirm("거주 종료 요청에 맞아요 · 거주 종료")).toBe(true)
  expect(needsFinalConfirm("정산 끝내기 · 양측 확인")).toBe(true)
  expect(needsFinalConfirm("정산 혼자 끝내기 · 답이 오지 않음")).toBe(true)
  expect(needsFinalConfirm("하자 등록")).toBe(false)
})

// F-14: 점검 확인 요청은 입주·퇴거를 가리지 않는 이름이에요
test("점검 확인 요청 카드와 알림은 입주 점검이라고 하지 않아요", () => {
  const card = cardFromHome(
    {
      requestId: "q1",
      kind: "INSPECTION_CONFIRM",
      status: "WAITING",
      target: { kind: "INSPECTION", id: "i1" },
      roomRecordId: "r1",
      openedAt: "2026-12-03T00:00:00Z",
    } as Parameters<typeof cardFromHome>[0],
    new Map([["r1", "409호"]]),
  )
  expect(card.title).toBe("점검 확인")
  expect(
    noticeTitle({
      kind: "RESPONSE",
      target: { kind: "INSPECTION", id: "i1" },
    } as Parameters<typeof noticeTitle>[0]),
  ).toBe("점검에 확인할 일이 있어요")
})
