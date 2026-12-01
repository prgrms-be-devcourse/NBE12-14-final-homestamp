import { describe, expect, test } from "vitest"
import { recordTimeText } from "../src/lib/repair-rules"

// 고친 내용·고친 이력의 시각 표시(서버 ISO → 한국 시각)
describe("recordTimeText", () => {
  test("서버 시각(UTC)은 한국 시각으로 분까지 보여요", () => {
    expect(recordTimeText("2026-12-01T02:16:05.579780Z")).toBe(
      "2026. 12. 1. 오전 11:16",
    )
  })

  test("목업 글자와 빈 값은 그대로 둬요", () => {
    expect(recordTimeText("2026. 12. 1. 오전 11:16:05")).toBe(
      "2026. 12. 1. 오전 11:16:05",
    )
    expect(recordTimeText(undefined)).toBe("")
  })
})
