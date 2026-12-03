import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import type { Room } from "../src/data/demo"
import { CounterpartNotice } from "../src/components/common/counterpart-notice"
import { connectionOf } from "../src/api/http-rooms"

// 06 ROOM-7a: 상대 없이 남긴 기록은 호실 맨 위에 한 번 "혼자 기록하고 있어요 · [상대 초대하기]"(08 8장).
// 서버 쪽(문자·요청이 생기지 않음)은 RepairRegisterApiTest와 #834 HTTP 여정 J6가 봐요
const room = (over: Partial<Room>): Room => ({
  id: "room-a",
  name: "101호",
  address: "서울 종로구 청운동",
  since: "2026-11-01",
  status: "거주 중",
  connection: "연결 전",
  received: false,
  ...over,
})

describe("ROOM-7a 혼자 기록 안내", () => {
  test.each(["EMPTY", "NUMBER_ONLY"] as const)(
    "상대 자리가 %s면 '연결 전'이라 안내가 한 번 보여요",
    (status) => {
      render(
        <CounterpartNotice
          room={room({ connection: connectionOf(status) })}
          role="임대인"
          moneyPage={false}
        />,
      )
      expect(screen.getAllByText("혼자 기록하고 있어요")).toHaveLength(1)
    },
  )

  test("[상대 초대하기]는 초대할 수 있을 때(onInvite)만 그리고 누르면 초대로 가요", () => {
    const onInvite = vi.fn()
    const { rerender } = render(
      <CounterpartNotice room={room({})} role="임대인" moneyPage={false} />,
    )
    expect(screen.queryByRole("button", { name: "상대 초대하기" })).toBeNull()

    rerender(
      <CounterpartNotice
        room={room({})}
        role="임대인"
        moneyPage={false}
        onInvite={onInvite}
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: "상대 초대하기" }))
    expect(onInvite).toHaveBeenCalledTimes(1)
  })

  test.each(["초대됨", "연결됨", "거절됨"] as const)(
    "%s이면 혼자 기록 안내는 없어요",
    (connection) => {
      render(
        <CounterpartNotice
          room={room({ connection })}
          role="임대인"
          moneyPage={false}
        />,
      )
      expect(screen.queryByText("혼자 기록하고 있어요")).toBeNull()
    },
  )
})
