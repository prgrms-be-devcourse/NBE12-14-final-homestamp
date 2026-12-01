import { expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { SentRequestLine } from "../src/features/notification/sent-request-line"
import { ApiError } from "../src/api/errors"
import {
  lineText,
  type SentRequest,
  type SentRequestsApi,
} from "../src/api/sent-requests"

// 보낸 쪽 통지 상태 한 줄과 [다시 보내기](#536): 서버가 준 line·resend만 그린다
const base: SentRequest = {
  requestId: "r1",
  kind: "DEFECT_CONFIRM",
  target: { kind: "REPAIR_CASE", id: "c1" },
  status: "WAITING",
  line: "SOON",
  renotified: false,
  remainingUntil: null,
  remainingEstimated: false,
  resend: null,
  history: [],
}
const session = { accountId: "me" }

function api(resend = vi.fn(async () => ({ noticeId: "n2" }))) {
  return {
    list: vi.fn(async () => []),
    resend,
  } as unknown as SentRequestsApi & {
    resend: typeof resend
  }
}

test("서버의 한 줄을 03 K 문구로 그리고 재통지면 다시 알렸어요를 앞에 붙인다", () => {
  expect(lineText({ line: "SOON", renotified: false })).toBe("곧 보낼게요")
  expect(lineText({ line: "LATER", renotified: false })).toBe(
    "내일 아침에 보낼게요",
  )
  expect(lineText({ line: "IN_APP", renotified: false })).toBe(
    "서비스 안 알림으로 알렸어요",
  )
  expect(lineText({ line: "VIEWED", renotified: true })).toBe(
    "다시 알렸어요 · 열어 봤어요",
  )
  // 모두 보내기 전 취소면 줄이 없다
  expect(lineText({ line: null, renotified: false })).toBeUndefined()
})

test("보냈어요는 남은 시간 대신 받으면 센다고 말하고 받았어요는 남은 시간을 보인다", () => {
  const now = new Date("2026-12-01T00:00:00Z")
  const { rerender } = render(
    <SentRequestLine
      item={{ ...base, line: "SENT" }}
      session={session}
      api={api()}
      onChanged={vi.fn()}
      now={now}
    />,
  )
  expect(screen.getByText(/받으면 그때부터 72시간을 세요/)).toBeTruthy()
  rerender(
    <SentRequestLine
      item={{
        ...base,
        line: "DELIVERED",
        remainingUntil: "2026-12-02T12:00:00Z",
      }}
      session={session}
      api={api()}
      onChanged={vi.fn()}
      now={now}
    />,
  )
  expect(screen.getByText(/1일 12시간 남음/)).toBeTruthy()
})

test("resend가 없으면 버튼이 없고 있으면 그 통지로 다시 보낸 뒤 목록을 다시 받는다", async () => {
  const a = api()
  const onChanged = vi.fn()
  const { rerender } = render(
    <SentRequestLine
      item={{ ...base, line: "FAILED" }}
      session={session}
      api={a}
      onChanged={onChanged}
    />,
  )
  expect(screen.queryByRole("button")).toBeNull()

  rerender(
    <SentRequestLine
      item={{ ...base, line: "FAILED", resend: "n1" }}
      session={session}
      api={a}
      onChanged={onChanged}
    />,
  )
  fireEvent.click(screen.getByRole("button", { name: /다시 보내기/ }))
  await waitFor(() => expect(onChanged).toHaveBeenCalledOnce())
  expect(a.resend).toHaveBeenCalledWith(session, "n1", expect.any(String))
})

test("연결 오류 뒤 다시 누르면 같은 멱등 키로 보내고 RESEND_USED면 정한 문구를 보인다", async () => {
  const resend = vi
    .fn()
    .mockRejectedValueOnce(
      new ApiError({ status: 0, code: "NETWORK", detail: "연결이 불안정해요" }),
    )
    .mockRejectedValueOnce(
      new ApiError({ status: 409, code: "RESEND_USED", detail: "x" }),
    )
  const a = api(resend)
  const onChanged = vi.fn()
  render(
    <SentRequestLine
      item={{ ...base, line: "FAILED", resend: "n1" }}
      session={session}
      api={a}
      onChanged={onChanged}
    />,
  )
  const button = screen.getByRole("button", { name: /다시 보내기/ })
  fireEvent.click(button)
  await screen.findByText("연결이 불안정해요")
  fireEvent.click(button)
  await screen.findByText("이 문자는 더 다시 보낼 수 없어요")
  expect(resend.mock.calls[0][2]).toBe(resend.mock.calls[1][2])
  expect(onChanged).toHaveBeenCalledOnce()
})
