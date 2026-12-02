import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { RespondButtons } from "../src/components/common/respond-buttons"

// 보류·이견을 [맞아요]로 바꾸기 전에 확인창을 띄워요(03 "나중에 답 바꾸기", 06 REP-2f)
describe("(맞아요로 답 바꾸기)", () => {
  test("누르면 바로 보내지 않고 확인창을 띄운다", () => {
    const onRespond = vi.fn()
    render(<RespondButtons answered="NEED_MORE" onRespond={onRespond} />)
    fireEvent.click(
      screen.getByRole("button", { name: "(맞아요로 답 바꾸기)" }),
    )
    expect(onRespond).not.toHaveBeenCalled()
    expect(screen.getByText("맞아요로 답을 바꿀까요?")).toBeTruthy()
    expect(screen.getByText(/보류에서 맞아요로 남고/)).toBeTruthy()
  })

  test("확인창에서 바꾸기를 누르면 ACK를 보낸다", async () => {
    const onRespond = vi.fn()
    render(<RespondButtons answered="DISPUTE" onRespond={onRespond} />)
    fireEvent.click(
      screen.getByRole("button", { name: "(맞아요로 답 바꾸기)" }),
    )
    fireEvent.click(screen.getByRole("button", { name: "맞아요로 바꾸기" }))
    await waitFor(() => expect(onRespond).toHaveBeenCalledWith("ACK", ""))
  })

  test("서버가 거절하면 확인창에 이유가 보인다", async () => {
    const onRespond = vi
      .fn()
      .mockResolvedValue("정산이 끝나 답을 바꿀 수 없어요.")
    render(<RespondButtons answered="NEED_MORE" onRespond={onRespond} />)
    fireEvent.click(
      screen.getByRole("button", { name: "(맞아요로 답 바꾸기)" }),
    )
    fireEvent.click(screen.getByRole("button", { name: "맞아요로 바꾸기" }))
    expect(
      await screen.findByText("정산이 끝나 답을 바꿀 수 없어요."),
    ).toBeTruthy()
  })
})

describe("최초 [맞아요] 확인창", () => {
  test("누르면 바로 보내지 않고 확인창을 띄운다", () => {
    const onRespond = vi.fn()
    render(
      <RespondButtons
        onRespond={onRespond}
        note="하자가 있다는 확인이에요. 수리비는 따로 정해요."
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: "맞아요" }))
    expect(onRespond).not.toHaveBeenCalled()
    expect(screen.getByText("맞아요로 확인할까요?")).toBeTruthy()
    expect(screen.getByText(/확인한 뒤에는 되돌릴 수 없어요/)).toBeTruthy()
  })

  test("확인창에서 확인을 누르면 ACK를 보낸다", async () => {
    const onRespond = vi.fn()
    render(<RespondButtons onRespond={onRespond} />)
    fireEvent.click(screen.getByRole("button", { name: "맞아요" }))
    fireEvent.click(screen.getByRole("button", { name: "맞아요 확인" }))
    await waitFor(() => expect(onRespond).toHaveBeenCalledWith("ACK", ""))
  })
})
