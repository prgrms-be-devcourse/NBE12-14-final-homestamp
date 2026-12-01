import { expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { MemberSmsLinkPage } from "../src/features/link/member-sms-link-page"
import { routeOfOpened, type NoticeOpened } from "../src/api/member-sms-link"
import type { Account } from "../src/api/auth"
import type { HomeStampApi } from "../src/api/types"

// 모은 문자(NOTI-1) 링크 /r/ 화면(#678 A 7298780547): batch로 갈 곳을 정하고, 그린 요청만 shown으로 열람을 적어요
const ROOM = "11111111-1111-4111-8111-111111111111"
const NOTICE = "22222222-2222-4222-8222-222222222222"
const A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
const B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
const REPAIR = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
const roomTarget = { kind: "ROOM_RECORD", id: ROOM }
const repairTarget = { kind: "REPAIR_CASE", id: REPAIR }

const account = { id: "me", smsEnabled: true } as Account

function fakeApi(opened: NoticeOpened) {
  const markRequestsShown = vi.fn(async () => ({ viewed: 1 }))
  const api = {
    openMemberNotice: vi.fn(async () => opened),
    markRequestsShown,
    answers: {
      list: vi.fn(async () => ({
        connected: true,
        cards: [{ requestId: B, title: "욕실 수전 · 지불 65,000" }],
      })),
    },
  } as unknown as HomeStampApi
  return { api, markRequestsShown }
}

function renderPage(api: HomeStampApi, onLeave = vi.fn()) {
  render(
    <MemberSmsLinkPage
      noticeId={NOTICE}
      account={account}
      api={api}
      onLogin={vi.fn()}
      onUpdateAccount={vi.fn()}
      onLeave={onLeave}
    />,
  )
  return onLeave
}

test("batch가 null이면 target, 0건이면 호실, 1건이면 그 건, 2건 이상이면 목록으로 간다", () => {
  const base = { roomRecordId: ROOM, target: roomTarget }
  expect(routeOfOpened({ ...base, batch: null }).kind).toBe("single")
  expect(routeOfOpened({ ...base, batch: [] })).toMatchObject({
    kind: "done",
    path: `/rooms/${ROOM}`,
  })
  expect(
    routeOfOpened({ ...base, batch: [{ requestId: B, target: repairTarget }] }),
  ).toMatchObject({ kind: "one", path: expect.stringContaining(REPAIR) })
  expect(
    routeOfOpened({
      ...base,
      batch: [
        { requestId: A, target: roomTarget },
        { requestId: B, target: repairTarget },
      ],
    }).kind,
  ).toBe("list")
})

test("2건 이상이면 확인할 것 목록을 그린 뒤 그 요청만 한 번 shown한다", async () => {
  const { api, markRequestsShown } = fakeApi({
    roomRecordId: ROOM,
    target: roomTarget,
    batch: [
      { requestId: A, target: roomTarget },
      { requestId: B, target: repairTarget },
    ],
  })
  const onLeave = renderPage(api)

  expect(await screen.findByText("확인할 것 2건")).toBeTruthy()
  expect(screen.getByText("욕실 수전 · 지불 65,000")).toBeTruthy()
  await waitFor(() => expect(markRequestsShown).toHaveBeenCalledOnce())
  expect(markRequestsShown).toHaveBeenCalledWith(
    { accountId: "me" },
    ROOM,
    [A, B],
    NOTICE,
  )

  fireEvent.click(screen.getByText("욕실 수전 · 지불 65,000"))
  expect(onLeave).toHaveBeenCalledWith(expect.stringContaining(REPAIR))
  expect(markRequestsShown).toHaveBeenCalledOnce()
})

test("남은 1건이면 기록 보기에서 그 건만 shown하고 상세로 간다", async () => {
  const { api, markRequestsShown } = fakeApi({
    roomRecordId: ROOM,
    target: roomTarget,
    batch: [{ requestId: B, target: repairTarget }],
  })
  const onLeave = renderPage(api)

  const go = await screen.findByRole("button", { name: "기록 보기" })
  fireEvent.click(go)
  fireEvent.click(go)
  await waitFor(() =>
    expect(onLeave).toHaveBeenCalledWith(expect.stringContaining(REPAIR)),
  )
  expect(markRequestsShown).toHaveBeenCalledWith(
    { accountId: "me" },
    ROOM,
    [B],
    NOTICE,
  )
  // 연타해도 한 번만
  expect(markRequestsShown).toHaveBeenCalledOnce()
  expect(onLeave).toHaveBeenCalledOnce()
})

test("모두 닫혔으면 끝났다고 알리고 shown하지 않는다", async () => {
  const { api, markRequestsShown } = fakeApi({
    roomRecordId: ROOM,
    target: roomTarget,
    batch: [],
  })
  const onLeave = renderPage(api)

  expect(await screen.findByText("이 문자의 확인은 모두 끝났어요")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "호실로 가기" }))
  expect(onLeave).toHaveBeenCalledWith(`/rooms/${ROOM}`)
  expect(markRequestsShown).not.toHaveBeenCalled()
})

test("혼자 나간 문자는 지금처럼 target으로 가고 shown하지 않는다", async () => {
  const { api, markRequestsShown } = fakeApi({
    roomRecordId: ROOM,
    target: repairTarget,
    batch: null,
  })
  const onLeave = renderPage(api)

  fireEvent.click(await screen.findByRole("button", { name: "기록 보기" }))
  expect(onLeave).toHaveBeenCalledWith(expect.stringContaining(REPAIR))
  expect(markRequestsShown).not.toHaveBeenCalled()
})
