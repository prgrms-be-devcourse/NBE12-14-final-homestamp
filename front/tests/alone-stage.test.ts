import { expect, test } from "vitest"
import type { Repair } from "@/data/demo"
import { repairStage } from "@/lib/repair-stage"

// 혼자 기록 중이면 기다릴 상대가 없어 수리 시작 전으로 보여요(테스트 피드백 13)
const r = { status: "확인 전", ack: "확인 대기" } as Repair

test("상대가 없으면 확인 기다림 대신 수리 시작 전", () => {
  expect(repairStage(r, true).text).toBe("수리 시작 전")
})

test("상대가 있으면 그대로 확인 기다리는 중", () => {
  expect(repairStage(r).text).toBe("확인 기다리는 중")
})
