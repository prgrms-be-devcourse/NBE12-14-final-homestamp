import { describe, expect, test } from "vitest"
import { noticeDestination } from "../src/lib/notice-destination"

// 알림을 눌렀을 때 갈 곳(App openNotice가 그대로 써요)
describe("noticeDestination", () => {
  test("거주 종료 안내는 그 호실의 퇴거·정산 화면으로 가요(#821)", () => {
    expect(
      noticeDestination({ roomId: "room-1", topic: "RESIDENCE_ENDED" }),
    ).toEqual({ page: "checkout", roomId: "room-1" })
  })

  test("수리 건이 있으면 주제와 상관없이 그 상세가 먼저예요", () => {
    expect(
      noticeDestination({
        roomId: "room-1",
        repairId: "case-1",
        topic: "RESIDENCE_ENDED",
      }),
    ).toEqual({ page: "detail", roomId: "room-1", repairId: "case-1" })
  })

  test("다른 호실 알림은 경과, 계정 알림은 내 계정 창이에요", () => {
    expect(
      noticeDestination({ roomId: "room-1", topic: "AUTOCLOSE_SOON" }),
    ).toEqual({ page: "timeline", roomId: "room-1" })
    expect(
      noticeDestination({ roomId: "", topic: "PASSWORD_CHANGED" }),
    ).toEqual({ page: "account" })
  })
})
