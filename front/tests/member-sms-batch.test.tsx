import { expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { MemberSmsLinkPage } from "../src/features/link/member-sms-link-page"
import {
  clearShown,
  dropShown,
  holdShown,
  leaveShown,
  routeOfOpened,
  takeShown,
  type NoticeOpened,
} from "../src/api/member-sms-link"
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
        cards: [
          // 홈의 줄에는 요청 ID가 없다(가짜 키). 종류·대상으로 찾는다. 같은 대상의 다른 종류 카드는 고르지 않는다
          {
            requestId: "AMOUNT_CONFIRM:REPAIR_CASE:x",
            kind: "AMOUNT_CONFIRM",
            targetKind: "REPAIR_CASE",
            targetId: REPAIR,
            roomId: ROOM,
            title: "욕실 수전 · 지불 65,000",
          },
          {
            requestId: "CLOSE_CONFIRM:REPAIR_CASE:x",
            kind: "CLOSE_CONFIRM",
            targetKind: "REPAIR_CASE",
            targetId: REPAIR,
            roomId: ROOM,
            title: "수리 끝 확인",
          },
        ],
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
    routeOfOpened({
      ...base,
      batch: [{ requestId: B, kind: "AMOUNT_CONFIRM", target: repairTarget }],
    }),
  ).toMatchObject({ kind: "one", path: expect.stringContaining(REPAIR) })
  expect(
    routeOfOpened({
      ...base,
      batch: [
        { requestId: A, kind: "END_REQUEST", target: roomTarget },
        { requestId: B, kind: "AMOUNT_CONFIRM", target: repairTarget },
      ],
    }).kind,
  ).toBe("list")
})

test("2건 이상이면 확인할 것 목록을 그린 뒤 그 요청만 한 번 shown한다", async () => {
  const { api, markRequestsShown } = fakeApi({
    roomRecordId: ROOM,
    target: roomTarget,
    batch: [
      { requestId: A, kind: "END_REQUEST", target: roomTarget },
      { requestId: B, kind: "AMOUNT_CONFIRM", target: repairTarget },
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

test("남은 1건이면 링크 화면에서는 shown하지 않고 상세가 뜬 뒤 앱이 꺼내 쓰게 맡긴다", async () => {
  const { api, markRequestsShown } = fakeApi({
    roomRecordId: ROOM,
    target: roomTarget,
    batch: [{ requestId: B, kind: "AMOUNT_CONFIRM", target: repairTarget }],
  })
  const onLeave = renderPage(api)

  const go = await screen.findByRole("button", { name: "기록 보기" })
  fireEvent.click(go)
  fireEvent.click(go)
  expect(onLeave).toHaveBeenCalledOnce()
  const path = onLeave.mock.calls[0][0] as string
  expect(path).toContain(REPAIR)
  // 상세가 뜨기 전에는 열람을 적지 않는다
  expect(markRequestsShown).not.toHaveBeenCalled()
  // 맡긴 값: 이 계정·호실·주소·그 한 건·연 통지
  // 호실을 받은 것으로는 꺼내지 않는다(수리 건 상세가 그 수리 건을 그려야 함)
  expect(takeShown("me", ROOM, "room", undefined, path)).toBeUndefined()
  expect(takeShown("me", ROOM, "repair", REPAIR, path)).toEqual({
    accountId: "me",
    roomId: ROOM,
    path,
    screen: "repair",
    subjectId: REPAIR,
    requestIds: [B],
    openedNoticeId: NOTICE,
  })
})

test("맡긴 shown은 같은 계정·호실·화면·주소일 때 한 번만 꺼내고 아니면 버리거나 남긴다", () => {
  const held = {
    accountId: "me",
    roomId: ROOM,
    path: `/rooms/${ROOM}/repairs/${REPAIR}`,
    screen: "repair" as const,
    subjectId: REPAIR,
    requestIds: [B],
    openedNoticeId: NOTICE,
  }
  const take = (
    account = "me",
    room = ROOM,
    subject = REPAIR,
    path = held.path,
  ) => takeShown(account, room, "repair", subject, path)
  // 다른 호실·다른 화면·다른 수리 건이 그린 것이면 남겨 둔다(맡긴 화면은 아직 받는 중)
  holdShown(held)
  expect(
    takeShown("me", "other-room", "repair", REPAIR, held.path),
  ).toBeUndefined()
  expect(takeShown("me", ROOM, "room", undefined, held.path)).toBeUndefined()
  expect(
    takeShown("me", ROOM, "settlement", undefined, held.path),
  ).toBeUndefined()
  expect(take("me", ROOM, "other-repair")).toBeUndefined()
  expect(take()).toEqual(held)
  expect(take()).toBeUndefined()
  // 맡긴 화면이 그렸는데 주소가 다르면 버린다
  holdShown(held)
  expect(take("me", ROOM, REPAIR, `/rooms/${ROOM}/timeline`)).toBeUndefined()
  expect(take()).toBeUndefined()
  // 다른 계정이면 버린다
  holdShown(held)
  expect(take("someone")).toBeUndefined()
  expect(take()).toBeUndefined()
  // 호실을 받지 못했으면 모든 화면 것을, 화면을 주면 그 화면 것만 버린다
  holdShown(held)
  dropShown("other-room")
  dropShown(ROOM, "settlement")
  expect(take()).toEqual(held)
  holdShown(held)
  dropShown(ROOM, "repair")
  expect(take()).toBeUndefined()
  holdShown(held)
  dropShown(ROOM)
  expect(take()).toBeUndefined()
  // 맡긴 주소가 아닌 곳으로 옮기면 버린다(링크 화면 자신은 빼고)
  holdShown(held)
  leaveShown(`/r/${NOTICE}`)
  leaveShown(held.path)
  expect(take()).toEqual(held)
  holdShown(held)
  leaveShown(`/rooms/${ROOM}`)
  expect(take()).toBeUndefined()
  // 로그아웃하면 버린다
  holdShown(held)
  clearShown()
  expect(take()).toBeUndefined()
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
