import { describe, expect, test } from "vitest"
import { SHARE_ROWS } from "../src/features/room/invite-form"
import {
  SHARED_ITEMS,
  SHARE_PERIOD,
  SHARE_STOP_DETAIL,
  SHARE_STOP_NOTE,
  SHARE_STOP_ROW,
} from "../src/lib/share-consent"

// F-2(03 6-2): 공유 동의 문구가 실제로 상대에게 보이는 것(돈 기록·증빙 사진 포함)과 그만둘 수 있다는 것을 적어요
describe("기록 공유 동의 문구(F-2)", () => {
  test("보여 주는 것에 지불·수리비 제안·정산과 증빙 사진이 들어가요", () => {
    const rows = Object.fromEntries(SHARE_ROWS("집주인", "010-****-5678"))
    expect(rows["보여 주는 것"]).toBe(SHARED_ITEMS)
    for (const word of [
      "사진·설명",
      "행동과 시각",
      "지불",
      "수리비 제안",
      "정산",
      "증빙 사진",
    ])
      expect(SHARED_ITEMS).toContain(word)
    expect(rows["목적"]).toContain("정산")
    expect(rows["기간"]).toContain("정산 완료 뒤 1년")
  })

  test("언제든 그만둘 수 있다는 것과 그 뒤에 남는 것을 미리 알려요", () => {
    const rows = Object.fromEntries(SHARE_ROWS("집주인", "010-****-5678"))
    expect(rows["그만둘 수 있어요"]).toContain("언제든 그만둘 수 있어요")
    expect(SHARE_STOP_NOTE).toMatch(/^언제든 공유를 그만둘 수 있어요/)
    expect(SHARE_STOP_NOTE).toContain("보관 기간(정산 완료 뒤 1년)")
  })
})

// UX-8: 표의 "그만둘 수 있어요" 줄과 아래 글이 같은 말을 되풀이하지 않고, 그만두면 달라지는 것과 보관 기간은 남아요
test("표와 함께 쓰는 그만두기 글은 표의 말을 되풀이하지 않는다", () => {
  expect(SHARE_STOP_ROW).toMatch(/언제든 그만둘 수 있어요/)
  expect(SHARE_STOP_DETAIL).not.toMatch(/언제든/)
  for (const kept of [
    "함께 기록하기는 끝나요",
    "서로 보이지 않고",
    "정산은 다시 공유한 뒤에",
  ])
    expect(SHARE_STOP_DETAIL).toContain(kept)
  // 이미 본 기록이 남는다는 말과 보관 기간은 표 줄에만 있어요
  expect(SHARE_STOP_DETAIL).not.toMatch(/보관 기간|이미 함께 본/)
  expect(SHARE_STOP_ROW).toMatch(/이미 함께 본 기록은 보관 기간까지/)
  expect(SHARE_PERIOD).toContain("정산 완료 뒤 1년")
})
