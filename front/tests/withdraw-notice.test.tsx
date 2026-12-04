import { beforeEach, expect, test, vi } from "vitest"
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react"
import { ApiError } from "../src/api/errors"
import type { WithdrawPreview } from "../src/api/auth"
import App from "../src/App"
import { WithdrawSection } from "../src/features/member/withdraw-section"
import {
  NO_ROOM_IMPACT_MESSAGE,
  SHARED_KEEP_NOTE,
  SOLO_PURGE_NOTE,
  WITHDRAW_CONFIRM_MESSAGE,
  WITHDRAW_NEEDS_PREVIEW_MESSAGE,
  WITHDRAW_PASSWORD_MISMATCH,
  WITHDRAW_PASSWORD_REQUIRED,
  WITHDRAWN_MESSAGE,
  withdrawPreviewLines,
} from "../src/features/member/withdraw-text"

vi.mock("../src/api/create-api", async () => {
  const f = await import("./support/fake-server")
  return { createApi: () => f.fakeApi(f.room302) }
})
vi.mock("../src/api/auth", async (importOriginal) => {
  const m = await importOriginal<typeof import("../src/api/auth")>()
  const fake = await import("./support/fake-auth")
  return { ...m, createAuth: fake.createLocalAuth }
})

// 탈퇴 전 안내(06 S-18 탈퇴 칸, KEEP-4c·4e, #464). 응답 칸은 06 4-1 GET /api/me/withdraw-preview(#461) 기준이에요.
const preview = (p: Partial<WithdrawPreview> = {}): WithdrawPreview => ({
  sharedRooms: 0,
  counterparts: 0,
  soloRooms: 0,
  deletedOnBothWithdrawn: 0,
  openRepairs: 0,
  ...p,
})
const noWithdraw = async () => undefined
// 앞 테스트의 주소가 남지 않게 해요(App 테스트가 /rooms로 가는지 봐요)
beforeEach(() => window.history.replaceState(null, "", "/"))
const section = () => screen.getByRole("region", { name: "탈퇴" })
const impact = () =>
  within(section())
    .getByRole("list", { name: "탈퇴하면 바뀌는 것" })
    .querySelectorAll("li")

test("KEEP-4e: 함께 쓴 호실·상대 수, 혼자 쓴 호실, 진행 중인 수리 건을 보여 준다", async () => {
  render(
    <WithdrawSection
      loadPreview={async () =>
        preview({
          sharedRooms: 2,
          counterparts: 2,
          soloRooms: 1,
          openRepairs: 3,
        })
      }
      onWithdraw={noWithdraw}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByRole("list", { name: "탈퇴하면 바뀌는 것" })
  expect([...impact()].map((li) => li.textContent)).toEqual([
    "함께 쓴 기록이 남는 호실 2개 · 상대 2명",
    "혼자 쓴 기록이라 바로 숨겨지는 호실 1개",
    "진행 중인 수리 3건",
  ])
  // 06 S-18·03 6-4 문구
  expect(within(section()).getByText(SOLO_PURGE_NOTE)).toBeTruthy()
  expect(within(section()).getByText(SHARED_KEEP_NOTE)).toBeTruthy()
})

test("0인 칸은 숨기고, 상대도 탈퇴한 호실은 있을 때만 보여 준다", () => {
  expect(withdrawPreviewLines(preview({ soloRooms: 2 }))).toEqual([
    "혼자 쓴 기록이라 바로 숨겨지는 호실 2개",
  ])
  expect(
    withdrawPreviewLines(
      preview({ sharedRooms: 1, counterparts: 1, deletedOnBothWithdrawn: 1 }),
    ),
  ).toEqual([
    "함께 쓴 기록이 남는 호실 1개 · 상대 1명",
    "상대도 탈퇴해 바로 숨겨지는 호실 1개",
  ])
  expect(withdrawPreviewLines(preview())).toEqual([])
})

test("공유를 그만둔 동안의 기록은 지워질 것과 상대에게 보일 것을 이름 없이 보여 준다(KEEP-4e)", () => {
  expect(
    withdrawPreviewLines(
      preview({
        sharedRooms: 1,
        counterparts: 1,
        unseenRecords: 2,
        revealedRecords: 3,
      }),
    ),
  ).toEqual([
    "함께 쓴 기록이 남는 호실 1개 · 상대 1명",
    "공유를 그만둔 동안 남긴 기록 2건은 상대가 본 적이 없어 지워져요",
    "상대가 공유를 그만둔 동안 남긴 기록 3건은 함께 만든 기록으로 남고, 탈퇴하면 상대에게도 보여요",
  ])
  // 0이거나 이전 서버가 보내지 않으면 줄이 없어요
  expect(
    withdrawPreviewLines(preview({ unseenRecords: 0, revealedRecords: 0 })),
  ).toEqual([])
})

test("영향받는 호실이 없으면 그렇다고 알린다", async () => {
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={noWithdraw}
      onOpenRooms={() => undefined}
    />,
  )
  expect(
    await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE),
  ).toBeTruthy()
})

test("안내를 못 불러오면 알리고 다시 불러올 수 있다", async () => {
  const load = vi
    .fn<() => Promise<WithdrawPreview>>()
    .mockRejectedValueOnce(new Error("연결이 끊겼어요."))
    .mockResolvedValueOnce(preview({ soloRooms: 1 }))
  render(
    <WithdrawSection
      loadPreview={load}
      onWithdraw={noWithdraw}
      onOpenRooms={() => undefined}
    />,
  )

  expect((await within(section()).findByRole("alert")).textContent).toContain(
    "탈퇴 전 안내를 불러오지 못했어요",
  )
  fireEvent.click(
    within(section()).getByRole("button", { name: "다시 불러오기" }),
  )
  expect(
    await within(section()).findByText(
      "혼자 쓴 기록이라 바로 숨겨지는 호실 1개",
    ),
  ).toBeTruthy()
  expect(load).toHaveBeenCalledTimes(2)
})

test("[내려받기]는 내 호실 목록으로 보낸다", async () => {
  const onOpenRooms = vi.fn()
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={noWithdraw}
      onOpenRooms={onOpenRooms}
    />,
  )
  fireEvent.click(within(section()).getByRole("button", { name: "내려받기" }))
  expect(onOpenRooms).toHaveBeenCalledOnce()
})

test("KEEP-4c: 비밀번호 없이는 확인으로 넘어가지 않는다", async () => {
  const onWithdraw = vi.fn(async () => undefined)
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={onWithdraw}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  fireEvent.click(within(section()).getByRole("button", { name: "탈퇴하기" }))
  expect((await within(section()).findByRole("alert")).textContent).toBe(
    WITHDRAW_PASSWORD_REQUIRED,
  )
  expect(within(section()).queryByText(WITHDRAW_CONFIRM_MESSAGE)).toBeNull()
  expect(onWithdraw).not.toHaveBeenCalled()
})

test("KEEP-4c: 틀린 비밀번호는 칸 오류로 알리고 그 칸을 비운다", async () => {
  const onWithdraw = vi.fn(async () => {
    throw new ApiError({
      status: 400,
      code: "PASSWORD_MISMATCH",
      detail: "비밀번호가 맞지 않아요",
    })
  })
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={onWithdraw}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  const input = within(section()).getByLabelText(
    "비밀번호 다시 입력",
  ) as HTMLInputElement
  fireEvent.change(input, { target: { value: "wrong1234" } })
  fireEvent.click(within(section()).getByRole("button", { name: "탈퇴하기" }))
  // 한 번 더 확인
  expect(within(section()).getByText(WITHDRAW_CONFIRM_MESSAGE)).toBeTruthy()
  fireEvent.click(within(section()).getByRole("button", { name: "탈퇴하기" }))

  expect((await within(section()).findByRole("alert")).textContent).toBe(
    WITHDRAW_PASSWORD_MISMATCH,
  )
  expect(onWithdraw).toHaveBeenCalledWith("wrong1234")
  expect(input.value).toBe("")
  expect(input.getAttribute("aria-invalid")).toBe("true")
  // 포커스는 그린 뒤 effect에서 옮겨서, 느린 CI에서는 알림보다 늦을 수 있어요(#557)
  await waitFor(() => expect(document.activeElement).toBe(input))
  expect(within(section()).queryByText(WITHDRAW_CONFIRM_MESSAGE)).toBeNull()
})

test("한 번 더 확인에서 취소하면 탈퇴하지 않는다", async () => {
  const onWithdraw = vi.fn(async () => undefined)
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={onWithdraw}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  fireEvent.change(within(section()).getByLabelText("비밀번호 다시 입력"), {
    target: { value: "aaaa1111" },
  })
  fireEvent.click(within(section()).getByRole("button", { name: "탈퇴하기" }))
  fireEvent.click(within(section()).getByRole("button", { name: "취소" }))
  expect(within(section()).queryByText(WITHDRAW_CONFIRM_MESSAGE)).toBeNull()
  expect(document.activeElement).toBe(withdrawButton())
  expect(onWithdraw).not.toHaveBeenCalled()
})

async function login(email = "test@gmail.com", password = "aaaa1111") {
  fireEvent.change(await screen.findByLabelText("이메일"), {
    target: { value: email },
  })
  fireEvent.change(screen.getByLabelText("비밀번호"), {
    target: { value: password },
  })
  fireEvent.click(screen.getByRole("button", { name: "로그인", exact: true }))
}
async function openWithdraw() {
  await screen.findAllByText(/이 호실에서 세입자 쪽/)
  fireEvent.click(screen.getByRole("button", { name: "내 계정" }))
  const dialog = await screen.findByRole("dialog", { name: "내 계정" })
  const region = within(dialog).getByRole("region", { name: "탈퇴" })
  // 서버 없이 개발할 때의 고정 값(DEV_WITHDRAW_PREVIEW, 06 KEEP-4e 예시)
  await within(region).findByText("함께 쓴 기록이 남는 호실 2개 · 상대 2명")
  return region
}

test("내 계정 창에 탈퇴 칸이 있고, [내려받기]는 창을 닫고 내 호실 목록으로 간다", async () => {
  render(<App />)
  await login()
  const withdraw = await openWithdraw()

  fireEvent.click(within(withdraw).getByRole("button", { name: "내려받기" }))
  expect(screen.queryByRole("dialog", { name: "내 계정" })).toBeNull()
  // 06 5-1: /rooms = 내 호실 목록
  expect(window.location.pathname).toBe("/rooms")
})

test("KEEP-4c: 틀린 비밀번호는 칸 오류, 맞으면 탈퇴하고 로그인 전 화면에서 알린다", async () => {
  render(<App />)
  await login()
  const withdraw = await openWithdraw()
  const input = within(withdraw).getByLabelText("비밀번호 다시 입력")
  const press = () =>
    fireEvent.click(within(withdraw).getByRole("button", { name: "탈퇴하기" }))

  fireEvent.change(input, { target: { value: "wrong1234" } })
  press()
  press()
  expect((await within(withdraw).findByRole("alert")).textContent).toBe(
    WITHDRAW_PASSWORD_MISMATCH,
  )

  fireEvent.change(input, { target: { value: "aaaa1111" } })
  press()
  press()
  expect(await screen.findByText(WITHDRAWN_MESSAGE)).toBeTruthy()
  expect(screen.queryByRole("dialog", { name: "내 계정" })).toBeNull()
  expect(window.location.pathname).toBe("/")

  // 탈퇴한 계정으로는 다시 로그인할 수 없어요
  await login()
  expect(
    await screen.findByText("이메일이나 비밀번호가 맞지 않아요."),
  ).toBeTruthy()
})

const withdrawButton = () =>
  within(section()).getByRole("button", {
    name: "탈퇴하기",
  }) as HTMLButtonElement
const typePassword = (value: string) =>
  fireEvent.change(within(section()).getByLabelText("비밀번호 다시 입력"), {
    target: { value },
  })

test("안내를 불러오는 중이거나 못 불러왔으면 탈퇴할 수 없다(KEEP-4e)", async () => {
  const load = vi
    .fn<() => Promise<WithdrawPreview>>()
    .mockRejectedValueOnce(new Error("연결이 끊겼어요."))
  render(
    <WithdrawSection
      loadPreview={load}
      onWithdraw={async () => undefined}
      onOpenRooms={() => undefined}
    />,
  )
  typePassword("aaaa1111")
  // 불러오는 중
  expect(within(section()).getByRole("status")).toBeTruthy()
  expect(withdrawButton().disabled).toBe(true)
  expect(withdrawButton().getAttribute("aria-describedby")).toBe(
    "account-withdraw-not-ready",
  )
  // 못 불러옴
  await within(section()).findByRole("button", { name: "다시 불러오기" })
  expect(withdrawButton().disabled).toBe(true)
  expect(
    within(section()).getByText(WITHDRAW_NEEDS_PREVIEW_MESSAGE),
  ).toBeTruthy()
})

test("확인하면 넣은 비밀번호로 탈퇴하고, 확인 영역에 상대 알림 안내와 포커스가 간다", async () => {
  const onWithdraw = vi.fn(async () => undefined)
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={onWithdraw}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  typePassword("aaaa1111")
  fireEvent.click(withdrawButton())
  expect(
    within(section()).getByText(
      "탈퇴하면 연결된 상대에게 서비스 안 알림이 가요.",
    ),
  ).toBeTruthy()
  expect(document.activeElement).toBe(withdrawButton())
  fireEvent.click(withdrawButton())
  await vi.waitFor(() => expect(onWithdraw).toHaveBeenCalledWith("aaaa1111"))
})

test("비밀번호 오류가 아닌 실패는 칸 아래에 알리고 확인을 닫는다", async () => {
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={async () => {
        throw new Error("잠시 뒤 다시 해 주세요.")
      }}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  typePassword("aaaa1111")
  fireEvent.click(withdrawButton())
  fireEvent.click(withdrawButton())
  expect((await within(section()).findByRole("alert")).textContent).toContain(
    "잠시 뒤 다시 해 주세요.",
  )
  expect(within(section()).queryByText(WITHDRAW_CONFIRM_MESSAGE)).toBeNull()
  expect(
    (within(section()).getByLabelText("비밀번호 다시 입력") as HTMLInputElement)
      .value,
  ).toBe("aaaa1111")
})

test("확인 중에 비밀번호를 고치면 확인이 풀린다", async () => {
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={async () => undefined}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  typePassword("aaaa1111")
  fireEvent.click(withdrawButton())
  typePassword("aaaa11112")
  expect(within(section()).queryByText(WITHDRAW_CONFIRM_MESSAGE)).toBeNull()
})

test("창의 다른 칸이 보내는 중이면 확인 단계의 버튼도 막는다", async () => {
  const { rerender } = render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={async () => undefined}
      onOpenRooms={() => undefined}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  typePassword("aaaa1111")
  fireEvent.click(withdrawButton())
  rerender(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={async () => undefined}
      onOpenRooms={() => undefined}
      disabled
    />,
  )
  expect(withdrawButton().disabled).toBe(true)
  expect(
    (
      within(section()).getByRole("button", {
        name: "취소",
      }) as HTMLButtonElement
    ).disabled,
  ).toBe(true)
  expect(
    (
      within(section()).getByRole("button", {
        name: "내려받기",
      }) as HTMLButtonElement
    ).disabled,
  ).toBe(true)
})

test("탈퇴를 보내는 동안 바쁘다고 알린다", async () => {
  let finish = () => {}
  const onBusyChange = vi.fn()
  render(
    <WithdrawSection
      loadPreview={async () => preview()}
      onWithdraw={() => new Promise<void>((r) => (finish = r))}
      onOpenRooms={() => undefined}
      onBusyChange={onBusyChange}
    />,
  )
  await within(section()).findByText(NO_ROOM_IMPACT_MESSAGE)
  typePassword("aaaa1111")
  fireEvent.click(withdrawButton())
  fireEvent.click(withdrawButton())
  expect(onBusyChange).toHaveBeenLastCalledWith(true)
  finish()
  await vi.waitFor(() => expect(onBusyChange).toHaveBeenLastCalledWith(false))
})
