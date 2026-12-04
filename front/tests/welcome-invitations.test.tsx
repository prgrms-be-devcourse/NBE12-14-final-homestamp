import { expect, test, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import { Welcome } from "../src/features/room/welcome"

// UX-13: 받은 초대가 있으면 4단계 안내를 접고 만들기를 낮춰요. 만들기는 없애지 않아요
test("받은 초대가 있으면 시작 안내를 줄이고 새 호실 만들기는 남긴다", () => {
  const onCreate = vi.fn()
  const { rerender } = render(
    <Welcome name="정다온" invitations={0} onCreate={onCreate} />,
  )
  expect(screen.getByText("입주 점검")).toBeTruthy()
  rerender(<Welcome name="정다온" invitations={1} onCreate={onCreate} />)
  expect(screen.queryByText("입주 점검")).toBeNull()
  expect(screen.getByText(/받은 초대가 있어요/)).toBeTruthy()
  screen.getByRole("button", { name: /새 호실 만들기/ }).click()
  expect(onCreate).toHaveBeenCalledTimes(1)
})
