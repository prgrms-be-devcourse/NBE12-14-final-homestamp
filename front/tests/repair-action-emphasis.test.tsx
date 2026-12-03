import { describe, expect, test, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import type { Repair, Role } from "../src/data/demo"
import type { RepairAction } from "../src/api/actions"
import { ApiProvider } from "../src/api"
import { RepairActions } from "../src/features/repair/repair-status"
import { fakeApi } from "./support/fake-server"
import { createDemo } from "./support/demo"

// 요청받은 일만 채운 버튼, 할 수 있는 일은 외곽선(06 화면표 S-12 2681~2686):
// 확인 기다림·보충 요청됨·이견에서는 [수리 시작]이 보조이고, 하자 맞아요 뒤에는 주 버튼이에요
const demo = createDemo()
const role: Role = "임차인"
const connected = demo.rooms.find((r) => r.id === "302")!

function startVariant(ack: Repair["ack"], actions: RepairAction[]) {
  const r: Repair = {
    ...structuredClone(demo.repairs[0]),
    author: role,
    ack,
    status: "확인 전",
    closeBy: undefined,
  }
  render(
    <ApiProvider api={fakeApi()} accountId="dev-tenant">
      <RepairActions
        r={r}
        room={connected}
        role={role}
        actions={actions}
        onCommand={vi.fn(async () => undefined)}
        onRecur={vi.fn()}
      />
    </ApiProvider>,
  )
  return screen
    .getByRole("button", { name: /수리 시작/ })
    .getAttribute("data-variant")
}

describe("수리 상세 버튼 위계", () => {
  test("하자 맞아요 뒤 수리 시작 전이면 [수리 시작]이 주 버튼이다", () => {
    expect(startVariant("확인됨", ["start"])).toBe("default")
  })

  test.each(["확인 대기", "보충 요청", "이견"] as const)(
    "%s이면 [수리 시작]은 보조(외곽선)다",
    (ack) => {
      expect(startVariant(ack, ["start"])).toBe("outline")
    },
  )

  test("보충 요청을 받아 보충할 수 있으면 [보충하고 다시 확인 요청]이 주 버튼이고 수리 시작은 보조다", () => {
    expect(startVariant("보충 요청", ["start", "supplement"])).toBe("outline")
    expect(
      screen
        .getByRole("button", { name: /보충하고 다시 확인 요청/ })
        .getAttribute("data-variant"),
    ).toBe("default")
  })

  test("끝난 건의 재발 버튼은 06 이름이고 다시 열지 않는다는 안내가 함께 보인다", () => {
    render(
      <RepairActions
        r={{
          ...structuredClone(demo.repairs[0]),
          status: "처리 완료",
          closeBy: undefined,
        }}
        room={connected}
        role={role}
        actions={["recur"]}
        onCommand={vi.fn(async () => undefined)}
        onRecur={vi.fn()}
      />,
    )
    expect(
      screen.getByRole("button", { name: "같은 곳 재발 · 새 수리 건" }),
    ).toBeTruthy()
    expect(screen.getByText(/이 건은 다시 열지 않아요/)).toBeTruthy()
  })
})
