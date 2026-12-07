import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, within } from "@testing-library/react"
import { ACK_TEXT_VERSIONS, type AuthApi } from "../src/api/auth"
import { AuthScreen } from "../src/features/auth/auth-screen"
import { PRIVACY_NOTICE_POINTS } from "../src/features/member/terms-text"
import { TRIAL_SETTLED_NOTE } from "../src/lib/trial-notice"

// 교육용 체험 운영 안내(v0.6, decisions 2026-12-07)
function fakeAuth(): AuthApi {
  return {
    mode: "http",
    requestPhoneCode: vi.fn(),
    verifyPhoneCode: vi.fn(),
    signup: vi.fn(),
    login: vi.fn(),
    restore: vi.fn(async () => null),
    logout: vi.fn(async () => undefined),
    getToken: () => undefined,
    onSessionEnd: () => () => undefined,
  }
}

describe("교육용 체험 안내", () => {
  test("가입 화면에서 휴대폰 번호 칸보다 먼저 체험 안내와 처리 안내·창구 링크가 보인다", () => {
    render(
      <AuthScreen auth={fakeAuth()} onDone={vi.fn()} initialMode="signup" />,
    )
    const box = screen.getByTestId("trial-notice")
    const text = box.textContent ?? ""
    expect(text).toContain("교육용 체험 서비스예요")
    expect(text).toContain("2026년 12월 21일까지 운영할 예정이에요")
    expect(text).toContain("본인 번호나 미리 동의받은 번호만")
    expect(text).toContain("1년 보관을 보장하지 않아요")
    expect(text).toContain("다른 곳으로 옮기지 않고")
    // 날짜·백업 잔존·완전 삭제를 약속하지 않아요
    expect(text).not.toMatch(/백업|완전히|21일에 삭제/)
    // 동의 항목처럼 보이지 않게 체크 칸·버튼이 없어요
    expect(within(box).queryByRole("checkbox")).toBeNull()
    expect(within(box).queryByRole("button")).toBeNull()
    expect(
      within(box)
        .getByRole("link", { name: "개인정보·권리 요청 안내" })
        .getAttribute("href"),
    ).toBe("/rights")
    const phone = screen.getByLabelText(/휴대폰 번호/)
    expect(
      box.compareDocumentPosition(phone) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy()
  })

  test("로그인 탭에서도 같은 안내가 보인다", () => {
    render(<AuthScreen auth={fakeAuth()} onDone={vi.fn()} />)
    expect(screen.getByTestId("trial-notice")).toBeTruthy()
  })

  test("가입 확인 항목의 처리 안내는 정식 1년 줄을 두고 체험 줄을 더해 새 판으로 보낸다", () => {
    expect(PRIVACY_NOTICE_POINTS).toContain(
      "기록은 고치거나 지우지 않고 덧붙이며, 정산 완료 뒤 1년 동안 읽기 전용으로 보관한 뒤 삭제해요.",
    )
    expect(
      PRIVACY_NOTICE_POINTS.some(
        (x) =>
          x.includes("교육용 체험 환경") &&
          x.includes("1년 보관을 보장하지 않고"),
      ),
    ).toBe(true)
    // 서버 terms.version.privacy-notice와 정확히 같아야 가입이 VERSION_CONFLICT로 거절되지 않아요
    expect(ACK_TEXT_VERSIONS).toEqual({
      age14: "v1",
      terms: "v1",
      privacyNotice: "2026-12-07",
    })
  })

  test("정산 완료 배너의 체험 예외는 1년 보관을 보장하지 않는다고만 하고 날짜를 약속하지 않는다", () => {
    expect(TRIAL_SETTLED_NOTE).toContain("1년 보관을 보장하지 않고")
    expect(TRIAL_SETTLED_NOTE).not.toMatch(/\d+일|백업/)
  })
})

// 가입 3단계 확인 항목에서도 새 체험 줄이 보이는지(가입 화면에 처리 안내를 그대로 보이는 부품)
test("가입 확인 항목에 체험 줄이 보인다", async () => {
  const auth = fakeAuth()
  auth.requestPhoneCode = vi.fn(async () => ({
    verificationId: "x",
    expiresAt: new Date(Date.now() + 5 * 60_000).toISOString(),
    delivered: true,
  }))
  auth.verifyPhoneCode = vi.fn(async () => ({ phoneToken: "T1" }))
  render(<AuthScreen auth={auth} onDone={vi.fn()} initialMode="signup" />)
  const type = (label: RegExp, value: string) =>
    fireEvent.change(screen.getByLabelText(label), { target: { value } })
  type(/휴대폰 번호/, "01012345678")
  fireEvent.click(screen.getByRole("button", { name: "인증번호 받기" }))
  await screen.findByRole("button", { name: "다시 받기" })
  type(/인증번호 6자리/, "123456")
  fireEvent.click(screen.getByRole("button", { name: "인증하기" }))
  await screen.findByLabelText(/이메일 · 로그인 아이디/)
  type(/이메일 · 로그인 아이디/, "seoyun@example.com")
  type(/^비밀번호$/, "abcd1234")
  type(/비밀번호 확인/, "abcd1234")
  type(/이름/, "정서윤")
  fireEvent.click(screen.getByRole("button", { name: "다음" }))
  await screen.findByRole("button", { name: "가입하기" })
  expect(
    screen.getAllByText(/지금은 교육용 체험 환경이라 2026년 12월 21일까지/)
      .length,
  ).toBeGreaterThan(0)
})
