import { describe, expect, test } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import {
  RIGHTS_CONTACT,
  RightsGuideBody,
  RightsGuideLink,
} from "../src/features/member/rights-guide"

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
    expect(RIGHTS_CONTACT).toBeNull()
    const { container } = render(<RightsGuideBody />)
    expect(screen.getByTestId("rights-contact-pending").textContent).toContain(
      "접수 창구를 정하고 있어요",
    )
    expect(container.querySelector("a")).toBeNull()
    expect(container.textContent).not.toMatch(/@|10일 안에/)
  })

  test("보조 링크를 누르면 같은 안내가 창으로 열린다", () => {
    render(<RightsGuideLink />)
    fireEvent.click(
      screen.getByRole("button", { name: "개인정보·권리 요청 안내" }),
    )
    expect(
      screen.getByRole("dialog", { name: "개인정보·권리 요청" }),
    ).toBeTruthy()
    expect(screen.getByText("스스로 할 수 있어요")).toBeTruthy()
  })
})
