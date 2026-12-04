import { expect, test } from "vitest"
import type { Room } from "../src/data/demo"
import { partsLockedReason, sharingStopLimits } from "../src/lib/workflows"

// F-19: 상대가 탈퇴한 호실은 서버가 공유 중단 제한을 풀어요(RoomSeats.sharingStoppedFor). 안내도 서버 판단과 맞춰요
const room = (counterpartStatus: string, myStatus = "SHARING_STOPPED") =>
  ({
    status: "거주 중",
    server: { myStatus, counterpartStatus },
  }) as unknown as Room

test("공유를 그만뒀고 상대가 연결돼 있으면 공유 중단 안내가 보여요", () => {
  expect(sharingStopLimits(room("CONNECTED"))).toBe(true)
  expect(partsLockedReason(room("CONNECTED"))).toContain("공유를 그만둔 동안")
})

test("상대가 탈퇴했으면 공유 중단 안내를 보이지 않아요", () => {
  expect(sharingStopLimits(room("WITHDRAWN"))).toBe(false)
  expect(partsLockedReason(room("WITHDRAWN"))).not.toContain("공유를")
})

test("공유를 그만두지 않았으면 안내가 없어요", () => {
  expect(sharingStopLimits(room("CONNECTED", "CONNECTED"))).toBe(false)
})
