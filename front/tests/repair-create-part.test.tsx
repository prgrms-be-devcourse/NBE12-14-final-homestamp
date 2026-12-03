import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import { ApiProvider } from "../src/api"
import { endpoints } from "../src/api/endpoints"
import { fakeApi, room302Parts } from "./support/fake-server"
import { createDemo } from "./support/demo"
import { Dialog, DialogContent } from "../src/components/ui/dialog"
import { RepairCreateForm } from "../src/features/repair/repair-create-form"
import { ZONE_PART_ERROR } from "../src/lib/record-commands"

// UX-6: 문맥 없이 연 새 하자 기록은 부위를 미리 골라 두지 않아요(예전에는 "욕실 › 천장"으로 저장됐어요)
function setup() {
  const list = room302Parts()
  const api = fakeApi((method, path) =>
    method === "GET" && path === endpoints.roomParts("302") ? list : undefined,
  )
  const create = vi.spyOn(api.repairCases, "create")
  const view = render(
    <ApiProvider api={api} accountId="dev-tenant">
      <Dialog open>
        <DialogContent>
          <RepairCreateForm
            room={createDemo().rooms.find((r) => r.id === "302")!}
            accountId="dev-tenant"
            manageParts={{ canEdit: true, lockedReason: "" }}
            onCreated={vi.fn()}
            onCancel={vi.fn()}
          />
        </DialogContent>
      </Dialog>
    </ApiProvider>,
  )
  const submit = () => fireEvent.submit(view.baseElement.querySelector("form")!)
  return { create, submit }
}

async function choose(name: string, option: string) {
  fireEvent.click(screen.getByRole("combobox", { name }))
  const o = await screen.findByRole("option", { name: option })
  o.focus()
  fireEvent.keyDown(o, { key: "Enter" })
}

describe("새 하자 기록의 부위", () => {
  test("문맥 없이 열면 구역·부위를 골라 두지 않고, 안 고르고 저장하면 부위 칸 아래에서 막아요", async () => {
    const { create, submit } = setup()
    const zone = await screen.findByRole("combobox", { name: "구역" })
    expect(zone.textContent).toMatch(/^구역 선택/)
    expect(screen.queryByRole("combobox", { name: "부위" })).toBeNull()

    const title = screen.getByLabelText("기록 제목") as HTMLInputElement
    fireEvent.change(title, { target: { value: "현관문 손잡이 흔들림" } })
    submit()
    expect(screen.getByRole("alert").textContent).toBe(ZONE_PART_ERROR)
    expect(create).not.toHaveBeenCalled()

    // 구역만 골라서는 부위가 정해지지 않아요(첫 부위를 골라 두지 않음)
    await choose("구역", "현관")
    const part = await screen.findByRole("combobox", { name: "부위" })
    expect(part.textContent).toMatch(/^부위 선택/)
    submit()
    expect(screen.getByRole("alert").textContent).toBe(ZONE_PART_ERROR)

    // 부위 목록 관리는 이 창 위에 열리고, 닫으면 쓰던 내용이 그대로예요
    fireEvent.click(
      screen.getByRole("button", { name: "부위 목록 관리로 가기" }),
    )
    expect(await screen.findByText("우리 집 부위 목록")).toBeTruthy()
    fireEvent.click(
      screen.getByRole("button", { name: "하자 기록으로 돌아가기" }),
    )
    await vi.waitFor(() =>
      expect(screen.queryByText("우리 집 부위 목록")).toBeNull(),
    )
    expect(title.value).toBe("현관문 손잡이 흔들림")

    // 부위를 직접 고르면 먼저 쓴 제목은 그대로이고 부위 오류는 사라져요
    fireEvent.click(screen.getByRole("combobox", { name: "부위" }))
    const opts = await screen.findAllByRole("option")
    opts[0].focus()
    fireEvent.keyDown(opts[0], { key: "Enter" })
    await vi.waitFor(() =>
      expect(
        screen.getByRole("combobox", { name: "부위" }).textContent,
      ).not.toMatch(/^부위 선택/),
    )
    expect(title.value).toBe("현관문 손잡이 흔들림")
    expect(screen.queryByText(ZONE_PART_ERROR)).toBeNull()
    submit()
    expect(screen.getByRole("alert").textContent).toBe(
      "수리 전 사진을 1장 이상 첨부해 주세요.",
    )
    expect(create).not.toHaveBeenCalled()
  })
})
