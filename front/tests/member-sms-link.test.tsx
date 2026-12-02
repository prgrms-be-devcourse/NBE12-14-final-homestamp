import { beforeEach, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { ApiError } from "../src/api/errors"
import { memberNoticeIdOf, pathOfOpened } from "../src/api/member-sms-link"
import type { HomeStampApi } from "../src/api/types"
import {
  MemberSmsLinkPage,
  SMS_ALREADY_OFF,
} from "../src/features/link/member-sms-link-page"
import App from "../src/App"

// #533 A: 회원 문자 링크 /r/{통지 ID}. 로그인 전에는 내용이 없고, 로그인 뒤 open을 불러 응답의 {roomRecordId, target}로만 상세에 가요.
// 문자 설정은 [끄기]를 누를 때만 POST /api/me(smsEnabled: false)로 바뀌어요(NOTI-8b)
const NOTICE = "0b6f9c1e-4d2a-4c1b-9f3e-2a7d5e8c9b10"
const ROOM = "7c1d2e3f-0000-4000-8000-000000000302"
const REPAIR = "9a8b7c6d-0000-4000-8000-0000000000aa"

const ctl = vi.hoisted(() => ({
  open: vi.fn(),
  update: vi.fn(),
  restored: false,
}))
vi.mock("../src/api/create-api", async (importOriginal) => {
  const m = await importOriginal<typeof import("../src/api/create-api")>()
  return {
    ...m,
    createApi: () => {
      const api = m.createApi()
      api.openMemberNotice = ctl.open
      return api
    },
  }
})
vi.mock("../src/api/auth", async (importOriginal) => {
  const m = await importOriginal<typeof import("../src/api/auth")>()
  const fake = await import("./support/fake-auth")
  return {
    ...m,
    createAuth: () => {
      const auth = fake.createLocalAuth()
      const update = auth.updateAccount.bind(auth)
      auth.updateAccount = (patch) => {
        ctl.update(patch)
        return update(patch)
      }
      // 이미 로그인한 채로 링크를 연 경우
      if (ctl.restored) {
        const restore = auth.restore.bind(auth)
        auth.restore = async () =>
          (await restore()) ?? auth.login("test@gmail.com", "aaaa1111")
      }
      return auth
    },
  }
})

beforeEach(() => {
  ctl.open.mockReset()
  ctl.update.mockReset()
  ctl.restored = false
  ctl.open.mockResolvedValue({
    roomRecordId: ROOM,
    target: { kind: "REPAIR_CASE", id: REPAIR },
  })
  window.history.replaceState(null, "", `/r/${NOTICE}`)
})

async function login() {
  fireEvent.change(await screen.findByLabelText("이메일"), {
    target: { value: "test@gmail.com" },
  })
  fireEvent.change(screen.getByLabelText("비밀번호"), {
    target: { value: "aaaa1111" },
  })
  fireEvent.click(screen.getByRole("button", { name: "로그인", exact: true }))
}

test("돌아올 주소는 같은 사이트의 /r/{UUID} 모양만 받는다", () => {
  expect(memberNoticeIdOf(`/r/${NOTICE}`)).toBe(NOTICE)
  expect(memberNoticeIdOf(`/r/${NOTICE}/`)).toBe(NOTICE)
  expect(memberNoticeIdOf(`/r/${NOTICE.toUpperCase()}`)).toBe(NOTICE)
  expect(memberNoticeIdOf("/r/abc")).toBeUndefined()
  expect(memberNoticeIdOf(`/r/${NOTICE}/rooms`)).toBeUndefined()
  expect(memberNoticeIdOf(`/r/${NOTICE}x`)).toBeUndefined()
  expect(memberNoticeIdOf(`/x/r/${NOTICE}`)).toBeUndefined()
  expect(memberNoticeIdOf(`//evil.example/r/${NOTICE}`)).toBeUndefined()
  expect(memberNoticeIdOf("/r/")).toBeUndefined()
})

test("상세 주소는 open 응답의 호실과 대상으로만 만든다", () => {
  const at = (kind: string) =>
    pathOfOpened({ roomRecordId: ROOM, target: { kind, id: REPAIR } })
  expect(at("REPAIR_CASE")).toBe(`/rooms/${ROOM}/repairs/${REPAIR}`)
  expect(at("INSPECTION")).toBe(`/rooms/${ROOM}/inspection`)
  expect(at("INSPECTION_ITEM")).toBe(`/rooms/${ROOM}/inspection`)
  expect(at("SETTLEMENT")).toBe(`/rooms/${ROOM}/checkout`)
  expect(at("SETTLEMENT_TRANSFER")).toBe(`/rooms/${ROOM}/checkout`)
  expect(at("ROOM_RECORD")).toBe(`/rooms/${ROOM}`)
  expect(at("PROGRESS_NOTE")).toBe(`/rooms/${ROOM}/timeline`)
  expect(at("CORRECTION_REQUEST")).toBe(`/rooms/${ROOM}/timeline`)
})

test("로그인 전에는 내용 없이 로그인만 보이고, 로그인하면 open 뒤 그 기록 상세로 간다", async () => {
  render(<App />)

  expect(await screen.findByText("문자로 받은 확인 요청이 있어요")).toBeTruthy()
  // 로그인 전에는 서버에 묻지 않아요(내용이 드러나지 않게)
  expect(ctl.open).not.toHaveBeenCalled()

  fireEvent.click(screen.getByRole("button", { name: "로그인하고 보기" }))
  // 로그인 화면으로 가도 돌아올 주소(/r/{UUID})는 그대로예요
  expect(window.location.pathname).toBe(`/r/${NOTICE}`)
  await login()

  await waitFor(() =>
    expect(window.location.pathname).toBe(`/rooms/${ROOM}/repairs/${REPAIR}`),
  )
  expect(ctl.open).toHaveBeenCalledTimes(1)
  expect(ctl.open.mock.calls[0][1]).toBe(NOTICE)
  // 열기도 로그인도 문자 설정을 바꾸지 않아요
  expect(ctl.update).not.toHaveBeenCalled()
})

test("로그인 화면에서 뒤로 가면 링크 화면으로 돌아온다", async () => {
  render(<App />)
  fireEvent.click(
    await screen.findByRole("button", { name: "로그인하고 보기" }),
  )
  expect(await screen.findByLabelText("이메일")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "문자 링크 화면으로" }))
  expect(await screen.findByText("문자로 받은 확인 요청이 있어요")).toBeTruthy()
  expect(ctl.open).not.toHaveBeenCalled()
})

test("이미 로그인한 채로 열면 바로 open을 부르고 [기록 보기]와 [문자 그만 받기]를 보여 준다", async () => {
  ctl.restored = true
  render(<App />)

  const view = await screen.findByRole("button", { name: "기록 보기" })
  expect(ctl.open).toHaveBeenCalledTimes(1)
  expect(screen.getByRole("button", { name: "문자 그만 받기" })).toBeTruthy()

  fireEvent.click(view)
  await waitFor(() =>
    expect(window.location.pathname).toBe(`/rooms/${ROOM}/repairs/${REPAIR}`),
  )
  expect(ctl.update).not.toHaveBeenCalled()
})

test("남의 통지·없는 통지(NOT_FOUND)면 내용 없이 안내하고 홈으로 보낸다", async () => {
  ctl.restored = true
  ctl.open.mockRejectedValue(
    new ApiError({ status: 404, code: "NOT_FOUND", detail: "찾을 수 없어요." }),
  )
  render(<App />)

  expect(
    await screen.findByText("이 계정으로 열 수 있는 기록이 아니에요"),
  ).toBeTruthy()
  expect(screen.queryByRole("button", { name: "기록 보기" })).toBeNull()
  fireEvent.click(screen.getByRole("button", { name: "홈으로" }))
  await waitFor(() => expect(window.location.pathname).toBe("/rooms"))
})

test("서버 오류면 다시 불러올 수 있다", async () => {
  ctl.restored = true
  ctl.open.mockRejectedValueOnce(
    new ApiError({ status: 500, detail: "잠시 문제가 생겼어요." }),
  )
  render(<App />)

  fireEvent.click(await screen.findByRole("button", { name: "다시 불러오기" }))
  expect(await screen.findByRole("button", { name: "기록 보기" })).toBeTruthy()
  expect(ctl.open).toHaveBeenCalledTimes(2)
})

test("[문자 그만 받기] → 로그인 → 03 K 안내 → [끄기]를 눌러야 smsEnabled가 false가 된다", async () => {
  render(<App />)

  fireEvent.click(await screen.findByRole("button", { name: "문자 그만 받기" }))
  await login()

  expect(await screen.findByText("문자를 그만 받을까요?")).toBeTruthy()
  expect(
    screen.getByText(/72시간 동안 답이 없을 때 상대 쪽에 '확인 없음'/),
  ).toBeTruthy()
  expect(screen.getByText(/번호는 지우지 않아요/)).toBeTruthy()
  // 안내를 본 것만으로는 바뀌지 않아요. 링크를 연 증거(open)는 남아요
  expect(ctl.update).not.toHaveBeenCalled()
  await waitFor(() => expect(ctl.open).toHaveBeenCalledTimes(1))
  expect(window.location.pathname).toBe(`/r/${NOTICE}`)

  fireEvent.click(screen.getByRole("button", { name: "끄기" }))

  expect(await screen.findByText("문자를 그만 받아요")).toBeTruthy()
  expect(ctl.update).toHaveBeenCalledExactlyOnceWith({ smsEnabled: false })
  fireEvent.click(screen.getByRole("button", { name: "기록 보기" }))
  await waitFor(() =>
    expect(window.location.pathname).toBe(`/rooms/${ROOM}/repairs/${REPAIR}`),
  )
})

test("[취소]하면 바꾸지 않고 링크 화면으로 돌아온다", async () => {
  ctl.restored = true
  render(<App />)

  fireEvent.click(await screen.findByRole("button", { name: "문자 그만 받기" }))
  fireEvent.click(await screen.findByRole("button", { name: "취소" }))

  expect(await screen.findByRole("button", { name: "기록 보기" })).toBeTruthy()
  expect(ctl.update).not.toHaveBeenCalled()
})

test('이미 꺼 두었으면 "이미 문자를 받지 않고 있어요"이고 [끄기]가 없다', async () => {
  const onUpdate = vi.fn()
  const onLeave = vi.fn()
  render(
    <MemberSmsLinkPage
      noticeId={NOTICE}
      account={{
        id: "dev-tenant",
        email: "test@gmail.com",
        name: "김냥냥",
        phone: "01011112222",
        smsEnabled: false,
        pendingAcknowledgements: [],
      }}
      api={{ openMemberNotice: ctl.open } as unknown as HomeStampApi}
      intent="stop"
      onLogin={vi.fn()}
      onUpdateAccount={onUpdate}
      onLeave={onLeave}
    />,
  )

  expect(await screen.findByText(SMS_ALREADY_OFF)).toBeTruthy()
  expect(screen.queryByRole("button", { name: "끄기" })).toBeNull()
  fireEvent.click(await screen.findByRole("button", { name: "기록 보기" }))
  expect(onLeave).toHaveBeenCalledWith(`/rooms/${ROOM}/repairs/${REPAIR}`)
  expect(onUpdate).not.toHaveBeenCalled()
})

test("끄다 실패하면 바뀌었다고 보이지 않고 다시 누를 수 있다", async () => {
  ctl.restored = true
  render(<App />)
  fireEvent.click(await screen.findByRole("button", { name: "문자 그만 받기" }))
  ctl.update.mockImplementationOnce(() => {
    throw new ApiError({ status: 0, detail: "연결이 불안정해요." })
  })
  fireEvent.click(await screen.findByRole("button", { name: "끄기" }))

  expect((await screen.findByRole("alert")).textContent).toContain(
    "연결이 불안정해요",
  )
  expect(screen.queryByText("문자를 그만 받아요")).toBeNull()
  expect(screen.getByRole("button", { name: "끄기" })).toBeTruthy()
})
