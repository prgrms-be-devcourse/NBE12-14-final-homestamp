import { beforeEach, expect, test, vi } from "vitest"
import { fireEvent, render, screen, within } from "@testing-library/react"
import { ConfirmCard } from "../src/components/common/confirm-card"
import type { AnswerCard, AnswerChoice, SendResult } from "../src/api/answers"

// 확인 카드 화면(03 1-4 "확인 카드", 08 12장, 06 NOTI-7c·7d, #490)
const card = (over: Partial<AnswerCard>): AnswerCard => ({
  requestId: "r",
  kind: "DEFECT_CONFIRM",
  targetId: "case",
  roomId: "room-1",
  title: "하자",
  openedAt: "2026-11-20T00:00:00Z",
  first: false,
  effect: "확인해야 하자로 인정돼요",
  answers: ["ACK", "NEED_MORE", "DISPUTE"],
  ...over,
})
const now = Date.now()
const five = [
  card({
    requestId: "a",
    title: "욕실 수전 · 하자",
    first: true,
    soloBy: "임대인",
    dueAt: new Date(now + 14.5 * 36e5).toISOString(),
    openedAt: "2026-11-21T00:00:00Z",
  }),
  card({
    requestId: "b",
    title: "방 벽지 · 하자",
    openedAt: "2026-11-22T00:00:00Z",
  }),
  card({
    requestId: "c",
    title: "현관문 · 하자",
    openedAt: "2026-11-23T00:00:00Z",
  }),
  card({
    requestId: "d",
    title: "창문 · 하자",
    openedAt: "2026-11-24T00:00:00Z",
  }),
  card({
    requestId: "e",
    title: "보일러 · 하자",
    openedAt: "2026-11-25T00:00:00Z",
  }),
]
const okAll = (choices: readonly AnswerChoice[]): Promise<SendResult[]> =>
  Promise.resolve(choices.map((c) => ({ requestId: c.requestId, ok: true })))

function show(
  cards: AnswerCard[] = five,
  onSend: (c: readonly AnswerChoice[]) => Promise<SendResult[]> = okAll,
) {
  return render(
    <ConfirmCard
      accountId="member-1"
      cards={cards}
      connected
      onSend={onSend}
      onOpenRecord={() => {}}
    />,
  )
}
const dialog = () => screen.getByRole("dialog")
const click = (name: string | RegExp, within_ = dialog()) =>
  fireEvent.click(within(within_).getByRole("button", { name }))

beforeEach(() => localStorage.clear())

test("NOTI-7c: 혼자 진행이 열리는 하나는 '먼저' 칸에 남은 시간과 함께, 나머지는 시간 없이 보인다", () => {
  show()
  expect(screen.getByText("먼저 보면 좋아요 (1)")).toBeTruthy()
  expect(screen.getByText("정산 전까지 보면 돼요 (4)")).toBeTruthy()
  expect(
    screen.getByText(
      "14시간 안에 답하지 않으면 집주인이 혼자 진행할 수 있어요",
    ),
  ).toBeTruthy()
  // 여러 기록을 한꺼번에 맞다고 하는 버튼은 없다
  expect(screen.queryByRole("button", { name: /모두/ })).toBeNull()
})

test("한 건씩 '먼저' 칸부터 넘기며 고르고, 요약을 본 뒤 고른 것만 보낸다", async () => {
  const onSend = vi.fn(okAll)
  show(five, onSend)
  fireEvent.click(screen.getByRole("button", { name: /확인 시작/ }))
  expect(within(dialog()).getByText("욕실 수전 · 하자")).toBeTruthy()
  expect(within(dialog()).getByText(/1\/5/)).toBeTruthy()
  click("맞아요")
  expect(
    within(dialog())
      .getByRole("button", { name: /맞아요/ })
      .getAttribute("aria-pressed"),
  ).toBe("true")
  click(/다음/)
  expect(within(dialog()).getByText("방 벽지 · 하자")).toBeTruthy()
  click("나중에")
  click("이견")
  // 사유를 적기 전에는 다음으로 가지 않는다
  expect(
    within(dialog())
      .getByRole("button", { name: /다음/ })
      .hasAttribute("disabled"),
  ).toBe(true)
  fireEvent.change(within(dialog()).getByRole("textbox"), {
    target: { value: "사실과 달라요" },
  })
  click("요약 보기")
  expect(
    within(dialog()).getByText("맞아요 1 · 더 필요해요 0 · 이견 1"),
  ).toBeTruthy()
  click("보내기 (2건)")
  await screen.findByText("2건을 보냈어요.")
  const sent = onSend.mock.calls[0][0]
  expect(sent.map((c) => [c.requestId, c.answer, c.reason])).toEqual([
    ["a", "ACK", undefined],
    ["c", "DISPUTE", "사실과 달라요"],
  ])
  // 기록마다 멱등 키가 따로 있다
  expect(new Set(sent.map((c) => c.idempotencyKey)).size).toBe(2)
})

test("보낸 뒤 그사이 바뀐 건만 '내용이 바뀌어 보내지 못했어요'로 돌아온다", async () => {
  show(five, (choices) =>
    Promise.resolve(
      choices.map((c) =>
        c.requestId === "a"
          ? {
              requestId: c.requestId,
              ok: false as const,
              code: "VERSION_CONFLICT",
              message: "바뀌었어요",
            }
          : { requestId: c.requestId, ok: true as const },
      ),
    ),
  )
  fireEvent.click(screen.getByRole("button", { name: /확인 시작/ }))
  click("맞아요")
  click(/다음/)
  click("맞아요")
  click("요약 보기")
  click("보내기 (2건)")
  await screen.findByText("1건을 보냈어요.")
  expect(
    within(dialog()).getByText(
      "욕실 수전 · 하자 · 내용이 바뀌어 보내지 못했어요",
    ),
  ).toBeTruthy()
  expect(
    within(dialog()).getByRole("button", { name: "다시 보기" }),
  ).toBeTruthy()
})

test("NOTI-7d: 고른 채 떠나려 하면 묻고, 닫았다 다시 열면 '이어서 보내기'가 보인다", () => {
  const onSend = vi.fn(okAll)
  const first = show(five, onSend)
  fireEvent.click(screen.getByRole("button", { name: /확인 시작/ }))
  click("맞아요")
  click(/다음/)
  click("더 필요해요")
  fireEvent.change(within(dialog()).getByRole("textbox"), {
    target: { value: "영수증이 필요해요" },
  })
  click(/다음/)
  click("맞아요")
  fireEvent.keyDown(dialog(), { key: "Escape" })
  expect(within(dialog()).getByText("고른 3건을 보낼까요?")).toBeTruthy()
  // 보내지 않고 탭을 닫는다
  first.unmount()
  expect(onSend).not.toHaveBeenCalled()

  show(five, onSend)
  expect(screen.getByText("아직 보내지 않은 고른 것 3건이 있어요")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "이어서 보내기" }))
  expect(
    within(dialog()).getByText("맞아요 2 · 더 필요해요 1 · 이견 0"),
  ).toBeTruthy()
})

test("그사이 닫힌 건은 이어서 보내기에서 뺀다", () => {
  const first = show()
  fireEvent.click(screen.getByRole("button", { name: /확인 시작/ }))
  click("맞아요")
  click(/다음/)
  click("맞아요")
  first.unmount()
  show(five.filter((c) => c.requestId !== "a"))
  expect(screen.getByText("아직 보내지 않은 고른 것 1건이 있어요")).toBeTruthy()
})

test("서버에 아직 없으면 기록 화면에서 답하라고 안내한다", () => {
  render(
    <ConfirmCard
      accountId="member-1"
      cards={[]}
      connected={false}
      onSend={okAll}
      onOpenRecord={() => {}}
    />,
  )
  expect(screen.getByText(/아직 서버에 연결되지 않았어요/)).toBeTruthy()
})

test("점검처럼 기록 화면에서 고르는 건은 그 화면을 연다", () => {
  const onOpenRecord = vi.fn()
  render(
    <ConfirmCard
      accountId="member-1"
      cards={[
        card({
          requestId: "i",
          kind: "INSPECTION_CONFIRM",
          openInRecord: true,
        }),
      ]}
      connected
      onSend={okAll}
      onOpenRecord={onOpenRecord}
    />,
  )
  fireEvent.click(screen.getByRole("button", { name: /확인 시작/ }))
  click("기록 화면에서 고르기")
  expect(onOpenRecord).toHaveBeenCalledWith(
    expect.objectContaining({ requestId: "i" }),
  )
})
