import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { expect, it, vi } from "vitest"
import { ApiProvider } from "@/api"
import { createHttpApi } from "@/api/http-api"
import { HomeConfirmCard } from "@/components/common/confirm-card"
import { fakeServer } from "./support/fake-server"

it("홈에 표시한 요청만 서버가 준 ID로 호실별 열람 처리하고 해당 상세를 연다", async () => {
  const server = fakeServer((method, path) => {
    if (method === "GET" && path === "/api/me/home")
      return {
        rooms: { items: [{ id: "room-a", alias: "302호" }] },
        toAnswer: [
          ["req-a", "room-a", "repair-1"],
          ["req-b", "room-b", "repair-2"],
          [undefined, "room-b", "repair-3"],
        ].map(([requestId, roomRecordId, id]) => ({
          requestId,
          roomRecordId,
          kind: "DEFECT_CONFIRM",
          target: { kind: "REPAIR_CASE", id },
          status: "WAITING",
          openedAt: "2026-12-01T00:00:00Z",
        })),
      }
    if (method === "POST" && path.endsWith("/requests/shown")) {
      expect(screen.getAllByRole("button", { name: /하자 확인/ })).toHaveLength(
        3,
      )
      return { viewed: 1 }
    }
  })
  const api = createHttpApi(server.request)
  const open = vi.fn()
  render(
    <ApiProvider api={api}>
      <HomeConfirmCard accountId="account" onOpenRecord={open} />
    </ApiProvider>,
  )

  fireEvent.click((await screen.findByText("302호")).closest("button")!)
  expect(open).toHaveBeenCalledWith(
    expect.objectContaining({ targetId: "repair-1", roomId: "room-a" }),
  )
  await waitFor(() => {
    expect(server.calls.filter((call) => call.method === "POST")).toEqual([
      expect.objectContaining({
        path: "/api/rooms/room-a/requests/shown",
        body: { requestIds: ["req-a"] },
      }),
      expect.objectContaining({
        path: "/api/rooms/room-b/requests/shown",
        body: { requestIds: ["req-b"] },
      }),
    ])
  })
})

it("접힌(compact) 모드에서는 목록을 열기 전에는 열람을 보내지 않고 연 뒤에만 보낸다", async () => {
  const server = fakeServer((method, path) => {
    if (method === "GET" && path === "/api/me/home")
      return {
        rooms: { items: [{ id: "room-a", alias: "302호" }] },
        toAnswer: [
          ["req-a", "room-a", "repair-1"],
          ["req-b", "room-b", "repair-2"],
        ].map(([requestId, roomRecordId, id]) => ({
          requestId,
          roomRecordId,
          kind: "DEFECT_CONFIRM",
          target: { kind: "REPAIR_CASE", id },
          status: "WAITING",
          openedAt: "2026-12-01T00:00:00Z",
        })),
      }
    if (method === "POST" && path.endsWith("/requests/shown"))
      return { viewed: 1 }
  })
  const api = createHttpApi(server.request)
  render(
    <ApiProvider api={api}>
      <HomeConfirmCard accountId="account" compact onOpenRecord={vi.fn()} />
    </ApiProvider>,
  )

  const openList = await screen.findByRole("button", { name: /목록 보기/ })
  expect(server.calls.filter((call) => call.method === "POST")).toEqual([])

  fireEvent.click(openList)
  await waitFor(() => {
    expect(server.calls.filter((call) => call.method === "POST")).toEqual([
      expect.objectContaining({
        path: "/api/rooms/room-a/requests/shown",
        body: { requestIds: ["req-a"] },
      }),
      expect.objectContaining({
        path: "/api/rooms/room-b/requests/shown",
        body: { requestIds: ["req-b"] },
      }),
    ])
  })
})
