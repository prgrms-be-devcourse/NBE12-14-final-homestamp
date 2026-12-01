import { describe, expect, it, vi } from "vitest"
import { render, renderHook, screen, waitFor } from "@testing-library/react"
import type { ReactNode } from "react"
import { ApiContext } from "@/api/context"
import type { HomeMoneyLine } from "@/api/answers"
import { useRoomMoneyLeft } from "@/api/home-money"
import type { HomeStampApi } from "@/api/types"
import { moneyFromHome, type HomeMoneyBody } from "@/api/http-answers"
import { HomeMoneyNotice } from "@/features/payment/home-money-notice"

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

describe("HomeMoneyNotice", () => {
  it("이유 글만 보이고 금액은 없어요", () => {
    render(
      <HomeMoneyNotice
        line={moneyFromHome(body({ reason: "DISPUTED" }))}
        role="임차인"
        readOnly={false}
        onRecord={() => {}}
      />,
    )
    expect(screen.getByText("수리비에 이견이 있어요.")).toBeTruthy()
    expect(screen.queryByText(/원을 돌려줬다면/)).toBeNull()
    expect(screen.queryByRole("button")).toBeNull()
  })

  it("AMOUNT_GAP은 돌려받을 쪽에 [받았어요], 읽기 전용이면 버튼 없음", () => {
    const line = moneyFromHome(
      body({
        reason: "AMOUNT_GAP",
        transfer: { fromSide: "LANDLORD", toSide: "TENANT", amount: 30000 },
      }),
    )
    const { rerender } = render(
      <HomeMoneyNotice
        line={line}
        role="임차인"
        readOnly={false}
        onRecord={() => {}}
      />,
    )
    expect(screen.getByRole("button", { name: "받았어요" })).toBeTruthy()
    rerender(
      <HomeMoneyNotice
        line={line}
        role="임차인"
        readOnly
        onRecord={() => {}}
      />,
    )
    expect(screen.queryByRole("button")).toBeNull()
  })

  it("돌려줄 쪽은 [보냈어요]예요", () => {
    const line = moneyFromHome(
      body({
        reason: "AMOUNT_GAP",
        transfer: { fromSide: "LANDLORD", toSide: "TENANT", amount: 30000 },
      }),
    )
    render(
      <HomeMoneyNotice
        line={line}
        role="임대인"
        readOnly={false}
        onRecord={() => {}}
      />,
    )
    expect(screen.getByRole("button", { name: "보냈어요" })).toBeTruthy()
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

  it("그 호실 줄만 주고, 처음 읽는 동안은 undefined예요", async () => {
    const { wrapper } = setup(async () => ({
      moneyLeft: [mine("room-1", "a"), mine("room-2", "b")],
    }))
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    expect(result.current).toBeUndefined()
    await waitFor(() =>
      expect(result.current?.map((m) => m.repairCaseId)).toEqual(["a"]),
    )
  })

  it("실패하면 빈 목록이에요(카드 없음)", async () => {
    const { wrapper } = setup(async () => {
      throw new Error("down")
    })
    const { result } = renderHook(() => useRoomMoneyLeft("me", "room-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(result.current).toEqual([]))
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
    await waitFor(() => expect(result.current).toHaveLength(1))
    rerender({ refresh: "1" })
    await waitFor(() => expect(answersList).toHaveBeenCalledTimes(2))
    expect(result.current?.map((m) => m.repairCaseId)).toEqual(["a"])
    release({ moneyLeft: [] })
    await waitFor(() => expect(result.current).toEqual([]))
  })
})
