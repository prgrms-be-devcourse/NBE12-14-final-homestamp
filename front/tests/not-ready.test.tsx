import { render, screen, fireEvent } from "@testing-library/react"
import { expect, test, vi } from "vitest"
import { NotReady } from "@/components/common/not-ready"

// 아직 서버에 연결 전인 행동은 누르기 전에 "준비 중"으로 보이고 눌리지 않아요(테스트 피드백 10)
test("준비 전이면 안의 버튼을 누를 수 없고 준비 중이라고 알린다", () => {
  const click = vi.fn()
  render(
    <NotReady ready={false} note="지불 기록은 아직 준비 중이에요.">
      <button onClick={click}>지불 기록</button>
    </NotReady>,
  )
  const button = screen.getByRole("button", { name: "지불 기록" })
  expect((button as HTMLButtonElement).matches(":disabled")).toBe(true)
  fireEvent.click(button)
  expect(click).not.toHaveBeenCalled()
  expect(screen.getByText("준비 중")).toBeTruthy()
  expect(screen.getByText("지불 기록은 아직 준비 중이에요.")).toBeTruthy()
})

test("준비되면 그대로 그린다", () => {
  const click = vi.fn()
  render(
    <NotReady ready note="안 보여요">
      <button onClick={click}>지불 기록</button>
    </NotReady>,
  )
  fireEvent.click(screen.getByRole("button", { name: "지불 기록" }))
  expect(click).toHaveBeenCalledOnce()
  expect(screen.queryByText("준비 중")).toBeNull()
})
