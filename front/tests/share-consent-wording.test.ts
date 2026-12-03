import { describe, expect, test } from "vitest"
import { SHARE_ROWS } from "../src/features/room/invite-form"
import { SHARED_ITEMS, SHARE_STOP_NOTE } from "../src/lib/share-consent"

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
