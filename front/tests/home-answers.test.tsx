import { describe, expect, it, vi } from "vitest"
import { act, renderHook, waitFor } from "@testing-library/react"
import type { ReactNode } from "react"
import { ApiContext } from "@/api/context"
import type { AnswerCard } from "@/api/answers"
import {
  answerStepText,
  answersByRoom,
  firstAnswerOf,
  useHomeAnswers,
  type HomeAnswers,
} from "@/api/home-answers"
import { cardFromHome, type HomeToAnswerBody } from "@/api/http-answers"
import { recordRoute } from "@/lib/answer-cards"
import type { HomeStampApi } from "@/api/types"

// 홈 호실 카드의 다음 할 일이 맨 위 "내가 답할 것"(06 4-2 toAnswer)과 어긋나지 않게(#800)
const line = (over: Partial<HomeToAnswerBody>): HomeToAnswerBody => ({
  requestId: "req-1",
  roomRecordId: "room-1",
  kind: "DEFECT_CONFIRM",
  target: { kind: "REPAIR_CASE", id: "case-1" },
  parent: null,
  status: "WAITING",
  openedAt: "2026-12-02T00:10:00Z",
  dueAt: null,
  ...over,
})
const card = (over: Partial<HomeToAnswerBody>): AnswerCard =>
  cardFromHome(line(over), new Map())

describe("answerStepText", () => {
  const ready = (cards: AnswerCard[]): HomeAnswers => ({
    status: "ready",
    byRoom: answersByRoom(cards),
  })

  it("그 호실 요청만 세요", () => {
    const answers = ready([
      card({ requestId: "a" }),
      card({ requestId: "b", target: { kind: "REPAIR_CASE", id: "case-2" } }),
      card({ requestId: "c", roomRecordId: "room-2" }),
    ])
    expect(answerStepText(answers, "room-1")).toBe("확인할 일 2건이 있어요")
    expect(answerStepText(answers, "room-2")).toBe("확인할 일 1건이 있어요")
  })

  it("요청이 없다고 확인했을 때만 기존 문구를 쓰게 해요", () => {
    expect(answerStepText(ready([]), "room-1")).toBeUndefined()
    expect(
      answerStepText(ready([card({ roomRecordId: "room-2" })]), "room-1"),
    ).toBeUndefined()
  })

  it("읽는 중·읽기 실패는 0건으로 보지 않아요", () => {
    expect(answerStepText({ status: "loading" }, "room-1")).toBe(
      "답할 일을 불러오는 중이에요",
    )
    expect(answerStepText({ status: "failed" }, "room-1")).toBe(
      "답할 일을 불러오지 못했어요",
    )
  })

  it("홈 API가 연결되지 않은 판은 예전 문구를 그대로 둬요", () => {
    expect(answerStepText({ status: "unavailable" }, "room-1")).toBeUndefined()
  })
})

describe("firstAnswerOf", () => {
  it("그 호실에서 가장 먼저 열린 요청으로, 진행 기록 대상이면 상위 수리 건 상세로 가요", () => {
    const answers: HomeAnswers = {
      status: "ready",
      byRoom: answersByRoom([
        card({ requestId: "late", openedAt: "2026-12-02T03:00:00Z" }),
        card({
          requestId: "early",
          kind: "SITUATION_CHECK",
          target: { kind: "PROGRESS_NOTE", id: "note-1" },
          parent: { kind: "REPAIR_CASE", id: "case-9" },
          openedAt: "2026-12-02T01:00:00Z",
        }),
        card({
          requestId: "other-room",
          roomRecordId: "room-2",
          openedAt: "2026-12-01T00:00:00Z",
        }),
      ]),
    }
    const first = firstAnswerOf(answers, "room-1")!
    expect(first.serverRequestId).toBe("early")
    expect(recordRoute(first)).toEqual({ page: "detail", repairId: "case-9" })
  })

  it("확인 카드와 같은 순서예요: 먼저 칸이 앞이고, 같은 시각이면 종류·대상 순", () => {
    const later = card({ requestId: "later", openedAt: "2026-12-02T01:00:00Z" })
    const first = {
      ...card({ requestId: "first", openedAt: "2026-12-02T05:00:00Z" }),
      first: true,
    }
    expect(
      firstAnswerOf(
        { status: "ready", byRoom: answersByRoom([later, first]) },
        "room-1",
      )?.serverRequestId,
    ).toBe("first")
    // 같은 시각(표기만 다름)이면 종류 이름 순
    const a = card({
      requestId: "b-kind",
      kind: "SITUATION_CHECK",
      openedAt: "2026-12-02T01:00:00.000Z",
    })
    const b = card({
      requestId: "a-kind",
      kind: "AMOUNT_CONFIRM",
      openedAt: "2026-12-02T01:00:00Z",
    })
    expect(
      firstAnswerOf(
        { status: "ready", byRoom: answersByRoom([a, b]) },
        "room-1",
      )?.serverRequestId,
    ).toBe("a-kind")
  })

  it("읽기 전이나 실패면 갈 곳이 없어요", () => {
    expect(firstAnswerOf({ status: "loading" }, "room-1")).toBeUndefined()
    expect(firstAnswerOf({ status: "failed" }, "room-1")).toBeUndefined()
  })
})

describe("useHomeAnswers", () => {
  function setup(list: () => Promise<unknown>) {
    let notify = () => {}
    const answersList = vi.fn(list)
    const api = {
      answers: { list: answersList },
      records: {
        subscribe: (l: () => void) => {
          notify = l
          return () => {}
        },
      },
    } as unknown as HomeStampApi
    const wrapper = ({ children }: { children: ReactNode }) => (
      <ApiContext.Provider value={api}>{children}</ApiContext.Provider>
    )
    return { answersList, wrapper, notify: () => notify() }
  }

  it("다 읽기 전에는 loading이고, 읽으면 호실별로 묶어요", async () => {
    const { wrapper } = setup(async () => ({
      cards: [card({})],
      connected: true,
    }))
    const { result } = renderHook(() => useHomeAnswers("acc-1", "0"), {
      wrapper,
    })
    expect(result.current.status).toBe("loading")
    await waitFor(() => expect(result.current.status).toBe("ready"))
    expect(answerStepText(result.current, "room-1")).toBe(
      "확인할 일 1건이 있어요",
    )
  })

  it("읽기가 실패하면 failed예요(0건이 아님)", async () => {
    const { wrapper } = setup(async () => {
      throw new Error("down")
    })
    const { result } = renderHook(() => useHomeAnswers("acc-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(result.current.status).toBe("failed"))
  })

  it("기록을 다시 받으면(응답 뒤) 다시 읽어 문구가 바뀌어요", async () => {
    let cards = [card({})]
    const { wrapper, notify, answersList } = setup(async () => ({
      cards,
      connected: true,
    }))
    const { result } = renderHook(() => useHomeAnswers("acc-1", "0"), {
      wrapper,
    })
    await waitFor(() =>
      expect(answerStepText(result.current, "room-1")).toBe(
        "확인할 일 1건이 있어요",
      ),
    )
    cards = []
    act(() => notify())
    await waitFor(() =>
      expect(answerStepText(result.current, "room-1")).toBeUndefined(),
    )
    expect(answersList).toHaveBeenCalledTimes(2)
  })

  it("다시 읽다 실패하면 앞의 수를 버려요(답한 뒤 옛 수를 보이지 않게)", async () => {
    let fail = false
    const { wrapper, notify } = setup(async () => {
      if (fail) throw new Error("down")
      return { cards: [card({})], connected: true }
    })
    const { result } = renderHook(() => useHomeAnswers("acc-1", "0"), {
      wrapper,
    })
    await waitFor(() => expect(result.current.status).toBe("ready"))
    fail = true
    act(() => notify())
    await waitFor(() => expect(result.current.status).toBe("failed"))
  })

  it("계정이 없으면(로그인 전) 읽지 않고 예전 문구를 그대로 둬요", () => {
    const { wrapper, answersList } = setup(async () => ({
      cards: [card({})],
      connected: true,
    }))
    const { result } = renderHook(() => useHomeAnswers(undefined, "0"), {
      wrapper,
    })
    expect(result.current.status).toBe("unavailable")
    expect(answersList).not.toHaveBeenCalled()
  })

  it("앞 계정의 늦은 응답이 새 계정의 수를 덮지 않아요", async () => {
    const pending: Array<(v: unknown) => void> = []
    const { wrapper } = setup(
      () => new Promise((resolve) => pending.push(resolve)),
    )
    const { result, rerender } = renderHook(
      ({ id }) => useHomeAnswers(id, "0"),
      { wrapper, initialProps: { id: "acc-1" } },
    )
    rerender({ id: "acc-2" })
    // acc-2 응답(0건)이 먼저 오고, acc-1 응답(1건)이 늦게 와요
    await act(async () => pending[1]({ cards: [], connected: true }))
    await act(async () => pending[0]({ cards: [card({})], connected: true }))
    expect(result.current.status).toBe("ready")
    expect(answerStepText(result.current, "room-1")).toBeUndefined()
  })

  it("계정이 바뀌면 앞 계정의 수를 쓰지 않아요", async () => {
    const { wrapper } = setup(async () => ({
      cards: [card({})],
      connected: true,
    }))
    const { result, rerender } = renderHook(
      ({ id }) => useHomeAnswers(id, "0"),
      { wrapper, initialProps: { id: "acc-1" } },
    )
    await waitFor(() => expect(result.current.status).toBe("ready"))
    rerender({ id: "acc-2" })
    expect(result.current.status).toBe("loading")
  })
})
