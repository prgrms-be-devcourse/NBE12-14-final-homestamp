import { describe, expect, it } from "vitest"
import { httpAvailableActions } from "@/api/http-available-actions"
import type { Payment, Room } from "@/data/demo"

// HTTP 쪽 availableActions는 계산하지 않고 서버 응답에 담긴 값을 꺼내기만 해요(06 4-0)
describe("HTTP availableActions", () => {
  const room = {
    id: "r1",
    // 호실 상세의 availableActions는 room.server에 그대로 둬요(http-rooms)
    server: { availableActions: ["invite", "move-out"] },
  } as unknown as Room

  it("서버가 준 목록을 그대로 돌려준다", () => {
    expect(httpAvailableActions.room(room, "임차인")).toEqual([
      "invite",
      "move-out",
    ])
  })

  it("서버 값이 없으면 버튼을 만들지 않는다", () => {
    const p = { id: "p1" } as unknown as Payment
    expect(httpAvailableActions.payment(p, "임대인")).toEqual([])
  })

  it("링크로 보는 중(guest)이나 읽기 전용이면 빈 목록이다(공유 행동이 없을 때)", () => {
    expect(httpAvailableActions.room(room, "임차인", { guest: true })).toEqual(
      [],
    )
    expect(
      httpAvailableActions.room(room, "임차인", { readOnly: true }),
    ).toEqual([])
  })

  // F-15: 정산 완료(읽기 전용)여도 서버가 준 공유 행동은 남아요(06 4-3 resume-sharing, CONS-3i, 03 6-2 다시 동의)
  it("읽기 전용이면 서버가 준 공유 행동만 남기고, 손님에게는 주지 않는다", () => {
    const settled = {
      id: "r2",
      server: {
        availableActions: [
          "repair-cases",
          "resume-sharing",
          "reconsent-sharing",
          "stop-sharing",
          "move-out",
        ],
      },
    } as unknown as Room
    expect(
      httpAvailableActions.room(settled, "임차인", { readOnly: true }),
    ).toEqual(["resume-sharing", "reconsent-sharing", "stop-sharing"])
    expect(
      httpAvailableActions.room(settled, "임차인", {
        readOnly: true,
        guest: true,
      }),
    ).toEqual([])
  })
})
