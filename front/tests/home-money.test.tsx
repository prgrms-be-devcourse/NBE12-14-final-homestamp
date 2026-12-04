import { describe, expect, it, vi } from "vitest"
import {
  fireEvent,
  render,
  renderHook,
  screen,
  waitFor,
} from "@testing-library/react"
import type { ReactNode } from "react"
import { ApiContext } from "@/api/context"
import type { HomeMoneyLine } from "@/api/answers"
import {
  moneyLinesOf,
  useRoomMoneyLeft,
  type RoomMoneyLeft,
} from "@/api/home-money"
import type { HomeStampApi } from "@/api/types"
import { moneyFromHome, type HomeMoneyBody } from "@/api/http-answers"
import { HomeMoneyNotice } from "@/features/payment/home-money-notice"
import { HomeDashboard } from "@/components/common/home-dashboard"
import { createDemo } from "./support/demo"

// 홈 "수리비 정리가 남은 수리"(06 4-2 moneyLeft, MONEY-5, #369·#769). 서버 판단을 그대로 옮기고 금액은 AMOUNT_GAP만
const body = (over: Partial<HomeMoneyBody>): HomeMoneyBody => ({
  roomRecordId: "room-1",
  repairCaseId: "case-1",
  reason: "UNDECIDED",
  transfer: null,
  ...over,
})

describe("moneyFromHome", () => {
  it("AMOUNT_GAP은 서버 금액과 방향을 그대로 옮겨요", () => {
    const line = moneyFromHome(
      body({
        reason: "AMOUNT_GAP",
        transfer: { fromSide: "LANDLORD", toSide: "TENANT", amount: 30000 },
      }),
    )
    expect(line).toEqual({
      roomId: "room-1",
      repairCaseId: "case-1",
      reason: "AMOUNT_GAP",
      transfer: { from: "임대인", to: "임차인", amount: 30000 },
    })
  })

  it("AMOUNT_GAP이 아니면 금액을 만들지 않아요(서버가 잘못 실어도)", () => {
    const line = moneyFromHome(
      body({
        reason: "WAITING_AGREEMENT",
        transfer: { fromSide: "LANDLORD", toSide: "TENANT", amount: 1 },
      }),
    )
    expect(line.transfer).toBeNull()
  })
})

it("홈 수리 요약은 건수만 표시하고 수리비 상태는 목록에서 보여요", () => {
  const { rooms, repairs } = createDemo()
  const room = rooms[0]
  const repair = repairs[0]
  const line = moneyFromHome(
    body({ roomRecordId: room.id, repairCaseId: repair.id }),
  )
  const onGo = vi.fn()
  const moneyNotice = vi.fn()
  render(
    <HomeDashboard
      role="임차인"
      room={room}
      rooms={[room]}
      repairs={[repair]}
      events={[]}
      notices={[]}
      moneyLeft={[repair]}
      moneyLineOf={new Map([[repair.id, line]])}
      moneyNotice={moneyNotice}
      readOnly={false}
      nextStep={() => "확인할 일 1건이 있어요"}
      answerSlot={<span>확인할 일 1건</span>}
      sideFor={() => "임차인"}
      onOpenRepair={() => {}}
      onOpenRoom={() => {}}
      onGo={onGo}
      onNewRepair={() => {}}
      onNewRoom={() => {}}
    />,
  )
  expect(screen.queryByText("확인할 일 1건이 있어요")).toBeNull()
  expect(screen.queryByText("부담 미정")).toBeNull()
  expect(screen.queryByRole("heading", { name: "최근 수리" })).toBeNull()
  fireEvent.click(screen.getByRole("button", { name: "수리 전체 보기" }))
  expect(onGo).toHaveBeenCalledWith("repairs")
  fireEvent.click(screen.getByRole("button", { name: "수리비 남음 1건" }))
  expect(screen.getByRole("dialog", { name: "수리비 남음" })).toBeTruthy()
  expect(screen.getByText("부담 미정")).toBeTruthy()
  expect(moneyNotice).not.toHaveBeenCalled()
})

describe("HomeMoneyNotice", () => {
  it("AMOUNT_GAP은 누구에게나 상세로 가는 버튼 하나, 서버 금액·방향 그대로 넘기고 읽기 전용이면 없음", () => {
    const line = moneyFromHome(
      body({
        reason: "AMOUNT_GAP",
        transfer: { fromSide: "LANDLORD", toSide: "TENANT", amount: 30000 },
      }),
    )
    const onRecord = vi.fn()
    const { rerender } = render(
      <HomeMoneyNotice line={line} readOnly={false} onRecord={onRecord} />,
    )
    // 홈은 기록 권한을 정하지 않아요: 보냈어요/받았어요 대신 상세로 가는 버튼 하나
    expect(screen.queryByRole("button", { name: "보냈어요" })).toBeNull()
    expect(screen.queryByRole("button", { name: "받았어요" })).toBeNull()
    expect(
      screen.getByText("돌려줄 돈 · 집주인 → 세입자 30,000원"),
    ).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "지불 기록" }))
    expect(onRecord).toHaveBeenCalledWith("임대인", "임차인", 30000)
    rerender(<HomeMoneyNotice line={line} readOnly onRecord={onRecord} />)
    expect(screen.queryByRole("button")).toBeNull()
  })
})

describe("useRoomMoneyLeft", () => {
  const mine = (room: string, id: string): HomeMoneyLine => ({
    roomId: room,
    repairCaseId: id,
    reason: "UNDECIDED",
    transfer: null,
  })
  const setup = (list: () => Promise<{ moneyLeft?: HomeMoneyLine[] }>) => {
    const answersList = vi.fn(async () => ({
      cards: [],
      connected: true,
      ...(await list()),
    }))
    const api = { answers: { list: answersList } } as unknown as HomeStampApi
    const wrapper = ({ children }: { children: ReactNode }) => (
      <ApiContext.Provider value={api}>{children}</ApiContext.Provider>
    )
    return { answersList, wrapper }
  }

  const ids = (v: RoomMoneyLeft) =>
    v.status === "ready" ? v.lines.map((m) => m.repairCaseId) : v.status

  it("그 호실 줄만 주고, 처음 읽는 동안은 loading이에요", async () => {
    const { wrapper } = setup(async () => ({
      moneyLeft: [mine("room-1", "a"), mine("room-2", "b")],
    }))
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    expect(result.current.status).toBe("loading")
    await waitFor(() => expect(ids(result.current)).toEqual(["a"]))
  })

  it("처음 읽기가 실패하면 failed예요(성공한 빈 목록과 다름, #778)", async () => {
    const { wrapper } = setup(async () => {
      throw new Error("down")
    })
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(result.current.status).toBe("failed"))
    expect(moneyLinesOf(result.current)).toEqual([])
  })

  it("성공한 빈 목록은 ready []예요", async () => {
    const { wrapper } = setup(async () => ({ moneyLeft: [] }))
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(ids(result.current)).toEqual([]))
  })

  it("서버에 아직 없는 판(connected false)과 계정·호실이 없을 때도 unavailable이에요", async () => {
    const api = {
      answers: {
        list: vi.fn(async () => ({ cards: [], connected: false })),
      },
    } as unknown as HomeStampApi
    const wrapper = ({ children }: { children: ReactNode }) => (
      <ApiContext.Provider value={api}>{children}</ApiContext.Provider>
    )
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(result.current.status).toBe("unavailable"))
    const none = renderHook(() => useRoomMoneyLeft("me", undefined, "0"), {
      wrapper,
    })
    expect(none.result.current.status).toBe("unavailable")
  })

  it("moneyLeft를 주지 않는 판(목업)은 unavailable이에요", async () => {
    const { wrapper } = setup(async () => ({}))
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(result.current.status).toBe("unavailable"))
  })

  it("다시 읽는 동안 앞 결과를 그대로 둬요(깜빡이지 않음)", async () => {
    let release: (v: { moneyLeft: HomeMoneyLine[] }) => void = () => {}
    let calls = 0
    const { answersList, wrapper } = setup(() => {
      calls += 1
      if (calls === 1)
        return Promise.resolve({ moneyLeft: [mine("room-1", "a")] })
      return new Promise((r) => (release = r))
    })
    const { result, rerender } = renderHook(
      ({ refresh }) => useRoomMoneyLeft("me", "room-1", refresh),
      { wrapper, initialProps: { refresh: "0" } },
    )
    await waitFor(() => expect(ids(result.current)).toEqual(["a"]))
    rerender({ refresh: "1" })
    await waitFor(() => expect(answersList).toHaveBeenCalledTimes(2))
    expect(ids(result.current)).toEqual(["a"])
    // 다시 읽는 동안은 앞 결과라 stale(목록에 없다고 끝남으로 보지 않게, #778)
    expect(result.current.status === "ready" && result.current.stale).toBe(true)
    release({ moneyLeft: [] })
    await waitFor(() => expect(ids(result.current)).toEqual([]))
  })

  it("다시 읽다 실패하면 앞 결과를 그대로 둬요", async () => {
    let calls = 0
    const { answersList, wrapper } = setup(async () => {
      calls += 1
      if (calls === 1) return { moneyLeft: [mine("room-1", "a")] }
      throw new Error("down")
    })
    const { result, rerender } = renderHook(
      ({ refresh }) => useRoomMoneyLeft("me", "room-1", refresh),
      { wrapper, initialProps: { refresh: "0" } },
    )
    await waitFor(() => expect(ids(result.current)).toEqual(["a"]))
    rerender({ refresh: "1" })
    await waitFor(() => expect(answersList).toHaveBeenCalledTimes(2))
    await new Promise((r) => setTimeout(r, 0))
    expect(ids(result.current)).toEqual(["a"])
    expect(result.current.status === "ready" && result.current.stale).toBe(true)
  })
})
