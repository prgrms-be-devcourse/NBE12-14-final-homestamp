import { describe, expect, test } from "vitest"
import {
  isOtherSoloReason,
  soloReasonLabel,
  SOLO_REASON_TEXT,
} from "../src/lib/solo-reason"

// 목록·상세·알림이 같은 말로 미확인 이유를 보여요(03 4장 "'확인 없음' 화면 표시", 03 1-4 "연결 전 상대", #868)
describe("혼자 진행 이유의 화면 말", () => {
  test("연결 전 상대는 명세 문구 '당시 연결 전이었어요'예요", () => {
    expect(soloReasonLabel("NOT_CONNECTED")).toBe("당시 연결 전이었어요")
    expect(SOLO_REASON_TEXT.UNCONFIRMED).toBe("72시간 동안 답이 오지 않았어요")
  })
  test("시간이 지나 답이 없는 것만 72시간 문구를 쓰고, 없거나 모르는 값은 기존 문구로 둬요", () => {
    expect(isOtherSoloReason("NOT_CONNECTED")).toBe(true)
    expect(isOtherSoloReason("OPTED_OUT")).toBe(true)
    expect(isOtherSoloReason("UNCONFIRMED")).toBe(false)
    expect(isOtherSoloReason(null)).toBe(false)
    expect(isOtherSoloReason(undefined)).toBe(false)
    expect(isOtherSoloReason("FUTURE_REASON")).toBe(false)
    expect(soloReasonLabel("FUTURE_REASON")).toBeUndefined()
  })
})
