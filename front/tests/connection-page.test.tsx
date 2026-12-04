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

// 두 카드는 각자 자기 상태만 보여요. 공유 중단이 있으면 어느 카드에도 '함께 보는 중'이 없어요(03 6-6 9번)
describe("연결 화면 공유 중단 표시", () => {
  const cards = (myStatus: PartyStatus, counterpartStatus: PartyStatus) => {
    const base = roomFromSummary(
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
        mySide: "TENANT",
        counterpartStatus,
        joinedAway: false,
        nextStep: "NONE",
        createdAt: "2026-11-25T01:02:03Z",
      },
      "me",
    )
    const { container } = render(
      <ConnectionPage
        room={{ ...base, server: { ...base.server!, myStatus } }}
        role="임차인"
        readOnly
        sessionPhone="01012345678"
        roomHas={() => false}
        open={() => {}}
      />,
    )
    const [me, them] = container.querySelectorAll(".person-card")
    return { me: me.textContent ?? "", them: them.textContent ?? "" }
  }

  test("내가 그만뒀으면 내 카드가 공유 그만둠이고 상대 카드에 붙지 않는다", () => {
    const { me, them } = cards("SHARING_STOPPED", "CONNECTED")
    expect(me).toContain("공유 그만둠")
    expect(them).toContain("공유 유지")
    expect(them).not.toContain("그만둠")
    expect(me + them).not.toContain("함께 보는 중")
  })

  test("상대가 그만뒀으면 상대 카드가 상대가 공유 그만둠이다", () => {
    const { me, them } = cards("CONNECTED", "SHARING_STOPPED")
    expect(them).toContain("상대가 공유 그만둠")
    expect(me).toContain("공유 유지")
    expect(me).not.toContain("그만둠")
    expect(me + them).not.toContain("함께 보는 중")
  })

  test("둘 다 그만뒀으면 각자 카드에 붙는다", () => {
    const { me, them } = cards("SHARING_STOPPED", "SHARING_STOPPED")
    expect(me).toContain("공유 그만둠")
    expect(them).toContain("상대가 공유 그만둠")
  })

  test("함께 공유 중이면 두 카드 모두 함께 보는 중이다", () => {
    const { me, them } = cards("CONNECTED", "CONNECTED")
    expect(me).toContain("함께 보는 중")
    expect(them).toContain("함께 보는 중")
  })

  test("상대가 탈퇴했으면 상대 카드는 상대 탈퇴다", () => {
    const { them } = cards("SHARING_STOPPED", "WITHDRAWN")
    expect(them).toContain("상대 탈퇴")
  })
})
