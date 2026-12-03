import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { ApiProvider } from "../src/api"
import { createHttpApi } from "../src/api/http-api"
import { endpoints } from "../src/api/endpoints"
import type { InAppNotificationBody } from "../src/api/http-notifications"
import type { Notice, Room } from "../src/data/demo"
import { noticeDestination } from "../src/lib/notice-destination"
import { NotificationsPage } from "../src/pages/notifications-page"
import { fakeServer } from "./support/fake-server"

// 알림 줄 버튼 문구(08 부록 "거주 종료 안내" [정산 보기]). 문구만 다르고 갈 곳은 noticeDestination 그대로예요
const notice = (
  id: string,
  kind: InAppNotificationBody["kind"],
  topic: string | null,
  roomRecordId: string | null,
): InAppNotificationBody => ({
  id,
  kind,
  topic,
  roomRecordId,
  target: null,
  createdAt: "2026-12-01T00:00:00Z",
  read: false,
})
const rooms = [
  { id: "room-a", name: "101호", server: { mySide: "TENANT" } },
] as unknown as Room[]

function setup(notices: InAppNotificationBody[]) {
  const server = fakeServer((method, path) =>
    method === "GET" && path === endpoints.notifications ? notices : undefined,
  )
  const onOpen = vi.fn()
  render(
    <ApiProvider api={createHttpApi(server.request)} accountId="m1">
      <NotificationsPage
        accountId="m1"
        rooms={rooms}
        version={0}
        onOpen={onOpen}
        resume={{
          load: vi.fn(async () => []),
          actions: { loadPreview: vi.fn(), stop: vi.fn(), resume: vi.fn() },
        }}
      />
    </ApiProvider>,
  )
  return { onOpen }
}

describe("알림 줄 버튼 문구", () => {
  test("거주 종료 안내만 [정산 보기]이고 다른 호실 알림은 [기록 보기], 계정 알림은 [보기]예요", async () => {
    setup([
      notice("ended", "SERVICE", "RESIDENCE_ENDED", "room-a"),
      notice("soon", "SERVICE", "AUTOCLOSE_SOON", "room-a"),
      notice("photo", "INFO", "PHOTO_ERASED", "room-a"),
      notice("account", "INFO", "PASSWORD_CHANGED", null),
    ])
    await waitFor(() =>
      expect(screen.getAllByRole("button", { name: /보기$/ })).toHaveLength(4),
    )
    expect(screen.getAllByRole("button", { name: /정산 보기$/ })).toHaveLength(
      1,
    )
    expect(screen.getAllByRole("button", { name: /기록 보기$/ })).toHaveLength(
      2,
    )
    expect(
      screen
        .getAllByRole("button", { name: /보기$/ })
        .map((b) => b.textContent),
    ).toEqual(["정산 보기", "기록 보기", "기록 보기", "보기"])
  })

  test("[정산 보기]를 누르면 지금처럼 퇴거·정산 화면으로 가요", async () => {
    const { onOpen } = setup([
      notice("ended", "SERVICE", "RESIDENCE_ENDED", "room-a"),
    ])
    fireEvent.click(await screen.findByRole("button", { name: /정산 보기$/ }))
    await waitFor(() => expect(onOpen).toHaveBeenCalledTimes(1))
    const opened = onOpen.mock.calls[0][0] as Notice
    expect(noticeDestination(opened)).toEqual({
      page: "checkout",
      roomId: "room-a",
    })
  })
})
