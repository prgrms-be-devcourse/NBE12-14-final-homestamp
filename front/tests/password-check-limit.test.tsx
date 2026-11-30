import { beforeEach, expect, test } from "vitest"
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react"
import { ApiError } from "../src/api/errors"
import { createLocalAuth, PASSWORD_CHECK_DAILY_MEMBER } from "../src/api/auth"
import App from "../src/App"
import { WithdrawSection } from "../src/features/member/withdraw-section"
import {
  PASSWORD_CHECK_LIMITED,
  passwordCheckLimitedMessage,
} from "../src/features/member/password-check-text"
import { NO_ROOM_IMPACT_MESSAGE } from "../src/features/member/withdraw-text"

// 지금 비밀번호 확인 횟수 제한(06 0-1 password.check.daily.member, #269). 비밀번호 바꾸기·탈퇴를 합쳐 하루 10번,
// 넘으면 서버가 RATE_LIMITED 429 + Retry-After(다음 날 0시까지)로 답해요.
beforeEach(() => window.history.replaceState(null, "", "/"))

const limited = (retryAfter?: number) =>
  new ApiError({
    status: 429,
    code: "RATE_LIMITED",
    detail: "잠시 뒤에 다시 해 주세요",
    retryAfter,
  })

test("하루 한도로 막히면 내일 다시 하라고 알리고, 짧은 제한이면 서버 문구를 쓴다", () => {
  expect(passwordCheckLimitedMessage(limited(40_000))).toBe(
    PASSWORD_CHECK_LIMITED,
  )
  expect(passwordCheckLimitedMessage(limited(30))).toBe(
    "잠시 뒤에 다시 해 주세요",
  )
  expect(passwordCheckLimitedMessage(limited())).toBe(
    "잠시 뒤에 다시 해 주세요",
  )
  expect(
    passwordCheckLimitedMessage(
      new ApiError({ status: 400, code: "PASSWORD_MISMATCH" }),
    ),
  ).toBeUndefined()
})

test("탈퇴가 확인 한도로 막히면 칸 아래에 알리고 넣은 비밀번호는 남긴다", async () => {
  render(
    <WithdrawSection
      loadPreview={async () => ({
        sharedRooms: 0,
        counterparts: 0,
        soloRooms: 0,
        deletedOnBothWithdrawn: 0,
        openRepairs: 0,
      })}
      onWithdraw={async () => {
        throw limited(40_000)
      }}
      onOpenRooms={() => undefined}
    />,
  )
  const region = screen.getByRole("region", { name: "탈퇴" })
  await within(region).findByText(NO_ROOM_IMPACT_MESSAGE)
  const input = within(region).getByLabelText(
    "비밀번호 다시 입력",
  ) as HTMLInputElement
  fireEvent.change(input, { target: { value: "aaaa1111" } })
  fireEvent.click(within(region).getByRole("button", { name: "탈퇴하기" }))
  fireEvent.click(within(region).getByRole("button", { name: "탈퇴하기" }))

  expect((await within(region).findByRole("alert")).textContent).toContain(
    PASSWORD_CHECK_LIMITED,
  )
  expect(input.value).toBe("aaaa1111")
})

test("서버 없이 개발할 때도 비밀번호 바꾸기와 탈퇴를 합쳐 하루 한도까지만 확인한다", async () => {
  const auth = createLocalAuth()
  await auth.login("test@gmail.com", "aaaa1111")
  for (let i = 0; i < PASSWORD_CHECK_DAILY_MEMBER - 1; i++) {
    await expect(
      auth.changePassword("wrong1111", "bbbb2222"),
    ).rejects.toMatchObject({ code: "PASSWORD_MISMATCH" })
  }
  await expect(auth.withdraw("wrong1111")).rejects.toMatchObject({
    code: "PASSWORD_MISMATCH",
  })

  const e = await auth.withdraw("aaaa1111").catch((x: unknown) => x)
  expect(e).toMatchObject({ status: 429, code: "RATE_LIMITED" })
  expect((e as ApiError).retryAfter).toBeGreaterThan(0)
  await expect(
    auth.changePassword("aaaa1111", "bbbb2222"),
  ).rejects.toMatchObject({ code: "RATE_LIMITED" })
})

test("내 계정 창의 비밀번호 바꾸기가 한도로 막히면 내일 다시 하라고 알린다", async () => {
  render(<App />)
  fireEvent.change(await screen.findByLabelText("이메일"), {
    target: { value: "test@gmail.com" },
  })
  fireEvent.change(screen.getByLabelText("비밀번호"), {
    target: { value: "aaaa1111" },
  })
  fireEvent.click(screen.getByRole("button", { name: "로그인", exact: true }))
  await screen.findAllByText(/이 호실에서 세입자 쪽/)
  fireEvent.click(screen.getByRole("button", { name: "내 계정" }))
  const dialog = await screen.findByRole("dialog", { name: "내 계정" })
  fireEvent.click(
    within(dialog).getByRole("button", { name: "비밀번호 바꾸기" }),
  )
  const currentField = () =>
    within(dialog).getByLabelText("지금 비밀번호") as HTMLInputElement
  const fill = (current: string) => {
    fireEvent.change(currentField(), { target: { value: current } })
    fireEvent.change(within(dialog).getByLabelText("새 비밀번호"), {
      target: { value: "bbbb2222" },
    })
    fireEvent.change(within(dialog).getByLabelText("새 비밀번호 확인"), {
      target: { value: "bbbb2222" },
    })
    fireEvent.click(
      within(dialog).getByRole("button", { name: "비밀번호 저장" }),
    )
  }
  for (let i = 0; i < PASSWORD_CHECK_DAILY_MEMBER; i++) {
    fill("wrong1111")
    // 틀리면 지금 비밀번호 칸을 비워요
    await waitFor(() => expect(currentField().value).toBe(""))
  }

  fill("aaaa1111")
  expect(await within(dialog).findByText(PASSWORD_CHECK_LIMITED)).toBeTruthy()
  expect(currentField().value).toBe("aaaa1111")
})
