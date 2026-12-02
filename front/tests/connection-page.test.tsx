import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import { ConnectionPage } from "../src/pages/connection-page"
import { roomFromSummary } from "../src/api/http-rooms"
import type { PartyStatus } from "../src/data/demo"
import type { RoomAction } from "../src/api/actions"

// 연결 화면의 상대 카드 안내: 상대가 탈퇴했으면 '연결된 계정'이라고 하지 않아요(#241 리뷰, 03 L 탈퇴)
const show = (counterpartStatus: PartyStatus) =>
  render(
    <ConnectionPage
      room={roomFromSummary(
        {
          id: "r1",
          alias: "302호",
          region: {
            code: "3611010100",
            sido: "세종특별자치시",
            sigungu: null,
            dong: "반곡동",
          },
          status: "LIVING",
          mySide: "LANDLORD",
          counterpartStatus,
          joinedAway: false,
          nextStep: "NONE",
          createdAt: "2026-11-25T01:02:03Z",
        },
        "me",
      )}
      role="임대인"
      readOnly
      sessionPhone="01012345678"
      roomHas={() => false}
      open={() => {}}
    />,
  )

describe("연결 화면 상대 카드", () => {
  test("상대가 탈퇴했으면 탈퇴한 계정으로 안내한다", () => {
    show("WITHDRAWN")
    expect(screen.getByText(/탈퇴한 계정/)).toBeTruthy()
    expect(screen.queryByText("휴대폰 인증 후 연결된 계정")).toBeNull()
  })

  test("정상 연결은 그대로 연결된 계정이다", () => {
    show("CONNECTED")
    expect(screen.getByText("휴대폰 인증 후 연결된 계정")).toBeTruthy()
  })
})

// 번호 고쳐 다시 초대 버튼(#430): 서버가 준 availableActions에 counterpart-phone이 있을 때만 그려요
describe("연결 화면 번호 고쳐 다시 초대", () => {
  const room = (counterpartStatus: PartyStatus) =>
    roomFromSummary(
      {
        id: "r1",
        alias: "302호",
        region: {
          code: "3611010100",
          sido: "세종특별자치시",
          sigungu: null,
          dong: "반곡동",
        },
        status: "LIVING",
        mySide: "LANDLORD",
        counterpartStatus,
        joinedAway: false,
        nextStep: "NONE",
        createdAt: "2026-11-25T01:02:03Z",
      },
      "me",
    )
  const page = (
    counterpartStatus: PartyStatus,
    actions: RoomAction[],
    open = vi.fn(),
  ) => {
    render(
      <ConnectionPage
        room={room(counterpartStatus)}
        role="임대인"
        readOnly={false}
        sessionPhone="01012345678"
        roomHas={(a) => actions.includes(a)}
        open={open}
      />,
    )
    return open
  }

  test("거절됨 자리에 행동이 있으면 [번호 고쳐 다시 초대]가 다시 초대 창을 연다", () => {
    const open = page("REJECTED", ["counterpart-phone"])
    fireEvent.click(screen.getByRole("button", { name: /번호 고쳐 다시 초대/ }))
    expect(open).toHaveBeenCalledWith("reinvite")
    expect(screen.queryByRole("button", { name: /상대 초대하기/ })).toBeNull()
  })

  test("초대됨 자리는 [번호 고치기 · 다시 초대]로 보인다", () => {
    page("INVITED", ["counterpart-phone"])
    expect(
      screen.getByRole("button", { name: /번호 고치기 · 다시 초대/ }),
    ).toBeTruthy()
  })

  test("서버가 행동을 주지 않으면(#370 활성화 전) 다시 초대 버튼이 없다", () => {
    page("REJECTED", [])
    expect(screen.queryByRole("button", { name: /다시 초대/ })).toBeNull()
    expect(screen.queryByRole("button")).toBeNull()
  })
})
