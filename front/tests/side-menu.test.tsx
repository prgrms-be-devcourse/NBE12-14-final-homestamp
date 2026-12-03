import { describe, expect, test, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import { SideMenu } from "../src/components/common/side-menu"

// 볼 호실이 없으면 PC 주 메뉴를 숨겨요. 본문이 page와 상관없이 받은 초대·첫 호실 만들기만 그려서
// 메뉴를 눌러도 화면이 안 바뀌었어요(모바일 MobileTabbar와 같게). 알림·계정은 그대로 남아요
const show = (showNav?: boolean) =>
  render(
    <SideMenu
      page="rooms"
      showNav={showNav}
      openCount={0}
      invitations={1}
      roomOptions={[]}
      account={{ name: "유시헌", email: "me@example.com" }}
      roleText="임대인"
      onRoom={vi.fn()}
      onGo={vi.fn()}
      onNotifications={vi.fn()}
      onAccount={vi.fn()}
    />,
  )

describe("SideMenu 주 메뉴", () => {
  test("호실이 있으면 메뉴 4개를 보여 줘요", () => {
    show()
    const nav = screen.getByRole("navigation", { name: "주 메뉴" })
    expect(nav.querySelectorAll("button")).toHaveLength(4)
  })

  test("호실이 없으면 메뉴를 숨기고 알림·계정은 남겨요", () => {
    show(false)
    expect(screen.queryByRole("navigation", { name: "주 메뉴" })).toBeNull()
    expect(screen.getByRole("button", { name: "알림 0개" })).toBeTruthy()
    expect(screen.getByText("유시헌 님")).toBeTruthy()
  })
})
