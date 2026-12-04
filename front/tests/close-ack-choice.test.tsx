import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import type { Repair, Role } from "../src/data/demo"
import type { RepairCasesApi } from "../src/api/repair-cases"
import { RepairActions } from "../src/features/repair/repair-status"
import { createDemo } from "./support/demo"

// F-6(06 REP-3a): 수리 완료 확인 창의 하자 인정은 미리 고르지 않고, 직접 고른 것만 보내요.
// "하자는 따로 답할게요"(종료 확인만)도 그대로 고를 수 있어요
const demo = createDemo()
const role: Role = "임대인"
const repair = (): Repair => ({
  ...structuredClone(demo.repairs[0]),
  author: "임차인",
  ack: "확인 대기",
  status: "처리 중",
  closeBy: "임차인",
})

function setup() {
  const confirmClose = vi.fn(async () => undefined)
  const api = { confirmClose } as unknown as RepairCasesApi
  const onCommand = vi.fn(
    async (call: (a: RepairCasesApi, s: never) => Promise<unknown>) => {
      await call(api, {} as never)
      return undefined
    },
  )
  const r = repair()
  render(
    <RepairActions
      r={r}
      room={demo.rooms[0]}
      role={role}
      actions={["confirm-close"]}
      onCommand={onCommand}
      onRecur={vi.fn()}
    />,
  )
  const open = () =>
    fireEvent.click(screen.getByRole("button", { name: /수리 완료 확인/ }))
  const submit = () =>
    screen
      .getAllByRole("button", { name: "수리 완료 확인" })
      .find((b) => b.getAttribute("type") === "submit")!
  return { confirmClose, open, submit, r }
}

// 고르기 칸(Base UI Select)은 jsdom에서 클릭으로 고르지 않아 키보드로 골라요(record-forms.test와 같음)
async function pick(label: string) {
  const box = screen.getByRole("combobox", { name: "하자 인정" })
  if (box.getAttribute("aria-expanded") !== "true") fireEvent.click(box)
  const o = await screen.findByRole("option", { name: label })
  o.focus()
  fireEvent.keyDown(o, { key: "Enter" })
  await waitFor(() =>
    expect(
      screen.getByRole("combobox", { name: "하자 인정" }).textContent,
    ).toContain(label),
  )
}

describe("수리 완료 확인의 하자 인정(F-6)", () => {
  test("처음에는 아무것도 고르지 않았고 보내기 버튼이 막혀 있어요", async () => {
    const { open, submit, confirmClose } = setup()
    open()
    const field = await screen.findByRole("combobox", { name: "하자 인정" })
    expect(field.textContent).toContain("골라 주세요")
    expect(field.textContent).not.toContain("네, 하자도 맞아요")
    expect((submit() as HTMLButtonElement).disabled).toBe(true)
    fireEvent.click(submit())
    expect(confirmClose).not.toHaveBeenCalled()
  })

  test("하자도 맞아요를 직접 고르면 하자 맞아요까지 함께 보내요", async () => {
    const { open, submit, confirmClose, r } = setup()
    open()
    await pick("네, 하자도 맞아요")
    fireEvent.click(submit())
    await waitFor(() => expect(confirmClose).toHaveBeenCalledTimes(1))
    expect(confirmClose.mock.calls[0][2]).toEqual({
      alsoAckDefect: true,
      seenVersionNo: expect.anything(),
    })
    expect(r.id).toBe(confirmClose.mock.calls[0][1])
  })

  test("하자는 따로 답할게요를 고르면 종료 확인만 보내요", async () => {
    const { open, submit, confirmClose } = setup()
    open()
    await pick("하자는 따로 답할게요")
    fireEvent.click(submit())
    await waitFor(() => expect(confirmClose).toHaveBeenCalledTimes(1))
    expect(confirmClose.mock.calls[0][2]).toEqual({ alsoAckDefect: false })
  })

  test("창을 닫았다가 다시 열면 고른 것이 비어 있어요", async () => {
    const { open, submit } = setup()
    open()
    await pick("하자는 따로 답할게요")
    fireEvent.click(screen.getByRole("button", { name: "취소" }))
    await waitFor(() =>
      expect(screen.queryByRole("combobox", { name: "하자 인정" })).toBeNull(),
    )
    open()
    const field = await screen.findByRole("combobox", { name: "하자 인정" })
    expect(field.textContent).toContain("골라 주세요")
    expect((submit() as HTMLButtonElement).disabled).toBe(true)
  })
})
