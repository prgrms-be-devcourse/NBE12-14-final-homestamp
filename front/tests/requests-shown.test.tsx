import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import type { ReactNode } from "react"
import { ApiContext } from "../src/api/context"
import type { AnswerCard } from "../src/api/answers"
import { cardFromHome } from "../src/api/http-answers"
import {
  markShownInChunks,
  SHOWN_LIMIT,
  shownRequestIds,
} from "../src/api/requests-shown"
import type { HomeStampApi } from "../src/api/types"
import { RequestsShownDialog } from "../src/components/common/requests-shown-dialog"
import { HomeConfirmCard } from "../src/components/common/confirm-card"

// 연결을 마친 화면의 "확인할 것 N건"(06 LINK-1e·4-1 requests/shown, #471·#751):
// 그린 뒤 한 번만, 서버 요청 ID만, 100개씩. 0건·조회 실패면 띄우지 않고 부르지 않아요
const ROOM = "11111111-1111-4111-8111-111111111111"
const OTHER = "99999999-9999-4999-8999-999999999999"
const R1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
const R2 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

const card = (over: Partial<AnswerCard>): AnswerCard => ({
  requestId: "x",
  kind: "AMOUNT_CONFIRM",
  targetId: "t",
  roomId: ROOM,
  title: "금액 확인",
  openedAt: "2026-12-01T00:00:00Z",
  first: false,
  answers: [],
  ...over,
})

function setup(list: () => Promise<{ cards: AnswerCard[] }>) {
  const markRequestsShown = vi.fn(async () => ({ viewed: 1 }))
  const answersList = vi.fn(async () => ({
    connected: true,
    ...(await list()),
  }))
  const api = {
    markRequestsShown,
    answers: { list: answersList },
    records: { subscribe: () => () => {} },
  } as unknown as HomeStampApi
  const onClose = vi.fn()
  const view = (roomId: string | undefined): ReactNode => (
    <ApiContext.Provider value={api}>
      <RequestsShownDialog
        accountId="me"
        roomId={roomId}
        description="연결 전에 남긴 기록 가운데 내가 확인할 것이에요."
        onClose={onClose}
      />
    </ApiContext.Provider>
  )
  return { api, markRequestsShown, answersList, onClose, view }
}

test("호실 홈의 건수 요약만 봤을 때는 열람을 적지 않고 요청 목록을 열 때 적는다", async () => {
  const { api, markRequestsShown } = setup(async () => ({
    cards: [card({ requestId: R1, serverRequestId: R1, openInRecord: true })],
  }))
  render(
    <ApiContext.Provider value={api}>
      <HomeConfirmCard
        accountId="me"
        roomId={ROOM}
        embedded
        hideWhenEmpty
        onOpenRecord={() => {}}
      />
    </ApiContext.Provider>,
  )
  const trigger = await screen.findByRole("button", { name: "확인할 일 1건" })
  expect(markRequestsShown).not.toHaveBeenCalled()
  fireEvent.click(trigger)
  expect(screen.getByRole("dialog", { name: "확인할 일" })).toBeTruthy()
  expect(screen.getByText("금액 확인")).toBeTruthy()
  await waitFor(() =>
    expect(markRequestsShown).toHaveBeenCalledWith({ accountId: "me" }, ROOM, [
      R1,
    ]),
  )
})

describe("shownRequestIds", () => {
  test("서버 요청 ID가 있는 카드만, 겹치지 않게 보낸다(임시 카드 키는 보내지 않음)", () => {
    expect(
      shownRequestIds([
        card({ requestId: R1, serverRequestId: R1 }),
        card({ requestId: "AMOUNT_CONFIRM:PAYMENT:p:t" }),
        card({ requestId: R1, serverRequestId: R1 }),
        card({ requestId: R2, serverRequestId: R2 }),
      ]),
    ).toEqual([R1, R2])
  })
})

describe("markShownInChunks", () => {
  test("100개씩 나눠 보내고, 한 번 실패해도 나머지를 보낸다", async () => {
    const ids = Array.from({ length: 230 }, (_, i) => `id-${i}`)
    const markRequestsShown = vi
      .fn()
      .mockRejectedValueOnce(new Error("network"))
      .mockResolvedValue({ viewed: 1 })
    const api = { markRequestsShown } as unknown as HomeStampApi
    await markShownInChunks(api, "me", ROOM, ids)
    expect(markRequestsShown).toHaveBeenCalledTimes(3)
    const sizes = markRequestsShown.mock.calls.map(
      (c) => (c[2] as string[]).length,
    )
    expect(sizes).toEqual([SHOWN_LIMIT, SHOWN_LIMIT, 30])
    expect(markRequestsShown.mock.calls[0]).toEqual([
      { accountId: "me" },
      ROOM,
      ids.slice(0, 100),
    ])
  })

  test("보낼 ID가 없으면 부르지 않는다", async () => {
    const markRequestsShown = vi.fn()
    await markShownInChunks(
      { markRequestsShown } as unknown as HomeStampApi,
      "me",
      ROOM,
      [],
    )
    expect(markRequestsShown).not.toHaveBeenCalled()
  })
})

describe("RequestsShownDialog", () => {
  test("그 호실의 내가 답할 것만 그리고, 그린 뒤 서버 요청 ID로 한 번만 shown을 부른다", async () => {
    const { markRequestsShown, view } = setup(async () => ({
      cards: [
        card({ requestId: R1, serverRequestId: R1, title: "금액 확인" }),
        card({
          requestId: R2,
          serverRequestId: R2,
          kind: "PROPOSAL",
          title: "비용 제안 응답",
        }),
        card({ requestId: "z", serverRequestId: "z", roomId: OTHER }),
      ],
    }))
    const { rerender } = render(view(ROOM))
    expect(await screen.findByText("확인할 것 2건")).toBeTruthy()
    expect(screen.getByText("비용 제안 응답")).toBeTruthy()
    await waitFor(() => expect(markRequestsShown).toHaveBeenCalledOnce())
    expect(markRequestsShown).toHaveBeenCalledWith({ accountId: "me" }, ROOM, [
      R1,
      R2,
    ])
    rerender(view(ROOM))
    rerender(view(ROOM))
    expect(markRequestsShown).toHaveBeenCalledOnce()
  })

  test("[확인 카드 열기]는 창을 닫는다", async () => {
    const { onClose, view } = setup(async () => ({
      cards: [card({ requestId: R1, serverRequestId: R1 })],
    }))
    render(view(ROOM))
    fireEvent.click(
      await screen.findByRole("button", { name: /확인 카드 열기/ }),
    )
    expect(onClose).toHaveBeenCalled()
  })

  test("서버 요청 ID가 없는 줄(그 칸 전의 서버)은 목록에 보이지만 shown을 부르지 않는다", async () => {
    const { markRequestsShown, view } = setup(async () => ({
      cards: [card({ requestId: "AMOUNT_CONFIRM:PAYMENT:p:t" })],
    }))
    render(view(ROOM))
    expect(await screen.findByText("확인할 것 1건")).toBeTruthy()
    await new Promise((r) => setTimeout(r, 0))
    expect(markRequestsShown).not.toHaveBeenCalled()
  })

  test("0건이면 띄우지 않고 shown도 부르지 않으며 닫는다", async () => {
    const { markRequestsShown, onClose, view } = setup(async () => ({
      cards: [card({ requestId: "z", serverRequestId: "z", roomId: OTHER })],
    }))
    render(view(ROOM))
    await waitFor(() => expect(onClose).toHaveBeenCalled())
    expect(screen.queryByText(/확인할 것/)).toBeNull()
    expect(markRequestsShown).not.toHaveBeenCalled()
  })

  test("목록을 읽지 못하면 띄우지 않고 shown도 부르지 않는다", async () => {
    const { markRequestsShown, onClose, view } = setup(async () => {
      throw new Error("network")
    })
    render(view(ROOM))
    await waitFor(() => expect(onClose).toHaveBeenCalled())
    expect(screen.queryByText(/확인할 것/)).toBeNull()
    expect(markRequestsShown).not.toHaveBeenCalled()
  })

  test("연결한 호실이 없으면 읽지 않는다", () => {
    const { answersList, view } = setup(async () => ({ cards: [] }))
    render(view(undefined))
    expect(answersList).not.toHaveBeenCalled()
  })
})

describe("cardFromHome의 요청 ID", () => {
  const line = {
    roomRecordId: ROOM,
    kind: "AMOUNT_CONFIRM" as const,
    target: { kind: "PAYMENT", id: "pay-1" },
    status: "WAITING" as const,
    openedAt: "2026-12-01T00:00:00Z",
    dueAt: null,
  }

  test("서버가 requestId를 주면 그 값을 카드 ID와 서버 요청 ID로 쓴다", () => {
    const c = cardFromHome({ ...line, requestId: R1 }, new Map())
    expect(c.requestId).toBe(R1)
    expect(c.serverRequestId).toBe(R1)
  })

  test("주지 않으면 임시 키를 쓰고 서버 요청 ID는 비운다", () => {
    const c = cardFromHome(line, new Map())
    expect(c.requestId).toBe(
      "AMOUNT_CONFIRM:PAYMENT:pay-1:2026-12-01T00:00:00Z",
    )
    expect(c.serverRequestId).toBeUndefined()
  })
})

// UX-11: 연결·다시 공유 뒤에는 호실 화면이라 창만 닫으면 카드가 안 보였어요. 첫 카드의 기록을 열어요
test("[확인 카드 열기]는 창을 닫고 첫 확인 카드를 연다", async () => {
  const { api, onClose } = setup(async () => ({
    cards: [
      card({ requestId: R1, serverRequestId: R1, title: "하자 확인" }),
      card({ requestId: R2, serverRequestId: R2, title: "점검 확인" }),
    ],
  }))
  const onOpenCard = vi.fn()
  render(
    <ApiContext.Provider value={api}>
      <RequestsShownDialog
        accountId="me"
        roomId={ROOM}
        description="이 호실에서 내가 확인할 것이에요."
        onClose={onClose}
        onOpenCard={onOpenCard}
      />
    </ApiContext.Provider>,
  )
  fireEvent.click(await screen.findByRole("button", { name: /확인 카드 열기/ }))
  expect(onClose).toHaveBeenCalled()
  expect(onOpenCard).toHaveBeenCalledTimes(1)
  expect(onOpenCard.mock.calls[0][0].requestId).toBe(R1)
})
