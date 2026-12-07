import { describe, expect, test, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import { RIGHTS_CONTACT } from "../src/lib/rights-path"
import {
  RightsGuideBody,
  RightsGuideLink,
  RightsPage,
} from "../src/features/member/rights-guide"
import { isRightsPath } from "../src/lib/rights-path"
import { PRIVACY_NOTICE_POINTS } from "../src/features/member/terms-text"

// OPS-6: 정적 안내 하나. 접수 창구 주소가 정해지기 전에는 문의할 수 있는 것처럼 보이지 않아요
describe("개인정보·권리 요청 안내", () => {
  test("스스로 할 수 있는 것과 요청해야 하는 것을 나눠 보인다", () => {
    render(<RightsGuideBody />)
    for (const x of [
      "탈퇴",
      "기록 내려받기",
      "공유 그만두기",
      "내 기록 고치기",
      "개인정보가 보이는 사진 지우기",
      "문자 그만 받기",
    ])
      expect(screen.getByText(x)).toBeTruthy()
    // 없앤 '가리기'는 안내하지 않고, 문자 그만 받기는 두 경로를 다 알려요
    expect(screen.queryByText(/가리기/)).toBeNull()
    expect(screen.getByText(/문자 설정, 또는 받은 문자 링크/)).toBeTruthy()
    expect(screen.getByText("공동 기록의 삭제·처리정지 요구")).toBeTruthy()
    expect(screen.getByText("사진에 찍힌 다른 사람의 삭제 요청")).toBeTruthy()
  })

  test("창구 주소가 없으면 주소·링크·기한 약속 없이 '정하고 있어요'만 보인다", () => {
    const { container } = render(<RightsGuideBody contact={null} />)
    expect(screen.getByTestId("rights-contact-pending").textContent).toContain(
      "접수 창구를 정하고 있어요",
    )
    expect(container.querySelector("a")).toBeNull()
    expect(container.textContent).not.toMatch(/@|10일 안에/)
  })

  test("창구 주소가 정해지면 주소와 함께 10일은 삭제·처리정지 요구의 결과 통지에만 약속한다(03 969)", () => {
    const { container } = render(
      <RightsGuideBody contact="privacy@example.test" />,
    )
    expect(screen.queryByTestId("rights-contact-pending")).toBeNull()
    expect(container.textContent).toContain(
      "접수: privacy@example.test · 삭제·처리정지 요구는 받은 날부터 10일 안에 결과를 알려요.",
    )
    // 일반 문의·정정 요구에는 기한을 걸지 않아요
    expect(container.textContent?.match(/10일/g)).toHaveLength(1)
  })

  test("이견이 모든 정정 요구를 대신한다고 쓰지 않고, 그 밖의 정정은 창구로 잇는다", () => {
    render(<RightsGuideBody />)
    expect(
      screen.getByText(
        /이것으로 안 되는 정정 요구는 아래 '요청해야 하는 것'으로/,
      ),
    ).toBeTruthy()
    expect(
      screen.getByText("앱에서 고칠 수 없는 내 정보의 정정 요구"),
    ).toBeTruthy()
  })

  test("보조 링크는 토큰·사람 정보 없이 공개 주소 /rights로만 간다", () => {
    render(<RightsGuideLink />)
    const a = screen.getByRole("link", { name: "개인정보·권리 요청 안내" })
    expect(a.getAttribute("href")).toBe("/rights")
    // 쓰던 화면을 잃지 않게 새 탭, 지금 주소를 넘기지 않게 noreferrer
    expect(a.getAttribute("target")).toBe("_blank")
    expect(a.getAttribute("rel")).toContain("noreferrer")
  })

  test("공개 주소는 /rights와 /rights/만이다", () => {
    expect(isRightsPath("/rights")).toBe(true)
    expect(isRightsPath("/rights/")).toBe(true)
    expect(isRightsPath("/rights/x")).toBe(false)
    expect(isRightsPath("/l")).toBe(false)
  })

  test("교육용 체험 기간에는 운영 주인 메일을 창구로 쓴다(v0.6, decisions 2026-12-07)", () => {
    expect(RIGHTS_CONTACT).toMatch(/^[^@\s]+@[^@\s]+\.[^@\s]+$/)
  })

  test("공개 화면은 서버를 부르지 않고 체험 안내·처리 안내·창구를 보인다", () => {
    const fetchSpy = vi.spyOn(globalThis, "fetch")
    const { container } = render(<RightsPage />)
    expect(
      screen.getByRole("heading", { name: "개인정보·권리 요청" }),
    ).toBeTruthy()
    expect(screen.getByTestId("trial-notice").textContent).toContain(
      "2026년 12월 21일까지",
    )
    // 휴대폰 번호를 넣기 전에 볼 수 있도록 가입 확인 항목과 같은 처리 안내(정식 1년 줄 + 체험 줄)를 보여요
    expect(
      screen.getByRole("heading", { name: "개인정보 처리 안내" }),
    ).toBeTruthy()
    for (const x of PRIVACY_NOTICE_POINTS)
      expect(screen.getByText(x)).toBeTruthy()
    expect(screen.getByText("스스로 할 수 있어요")).toBeTruthy()
    expect(screen.queryByTestId("rights-contact-pending")).toBeNull()
    expect(container.textContent).toContain(`접수: ${RIGHTS_CONTACT}`)
    // 10일은 삭제·처리정지 요구의 결과 통지 한 곳에만(체험 안내·처리 안내에는 기한 약속 없음)
    expect(container.textContent?.match(/10일/g)).toHaveLength(1)
    // 날짜·백업을 약속하지 않아요
    expect(container.textContent).not.toMatch(/백업|완전히 삭제|21일에 삭제/)
    expect(fetchSpy).not.toHaveBeenCalled()
    fetchSpy.mockRestore()
  })
})
