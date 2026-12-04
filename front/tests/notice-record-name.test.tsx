import { describe, expect, test, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import { ApiProvider } from "../src/api"
import { createHttpApi } from "../src/api/http-api"
import { endpoints } from "../src/api/endpoints"
import type { InAppNotificationBody } from "../src/api/http-notifications"
import type { Room } from "../src/data/demo"
import {
  noticeDetailTab,
  noticeRecordName,
} from "../src/lib/notice-destination"
import { NotificationsPage } from "../src/pages/notifications-page"
import { fakeServer } from "./support/fake-server"

// 알림 줄의 기록 이름과 처음 탭(#931 알려 줌이 늘어 같은 호실의 줄을 구분해야 해요)
const rooms = [{ id: "room-a", name: "101호" }] as unknown as Room[]
// 화면이 받아 둔 수리 건(공유 중단 뒤 안 보이는 건·지워진 건은 여기 없어요)
const repairs = [
  { id: "case-1", title: "욕실 누수" },
  { id: "case-2", title: "현관문 손잡이" },
]
const info = (
  id: string,
  topic: string,
  target: InAppNotificationBody["target"],
): InAppNotificationBody => ({
  id,
  kind: "INFO",
  topic,
  roomRecordId: "room-a",
  target,
  createdAt: "2026-12-04T00:00:00Z",
  read: false,
})

function setup(notices: InAppNotificationBody[]) {
  const server = fakeServer((method, path) =>
    method === "GET" && path === endpoints.notifications ? notices : undefined,
  )
  render(
    <ApiProvider api={createHttpApi(server.request)} accountId="m1">
      <NotificationsPage
        accountId="m1"
        rooms={rooms}
        version={0}
        onOpen={vi.fn()}
        recordName={(n) => noticeRecordName(n, repairs)}
      />
    </ApiProvider>,
  )
}

describe("알림 줄의 기록 이름", () => {
  test("같은 호실의 같은 알림이라도 수리 건 이름으로 구분된다", async () => {
    setup([
      info("n1", "REPAIR_CLOSE_CONFIRMED", {
        kind: "REPAIR_CASE",
        id: "case-1",
      }),
      info("n2", "REPAIR_CLOSE_CONFIRMED", {
        kind: "REPAIR_CASE",
        id: "case-2",
      }),
    ])
    await waitFor(() =>
      expect(screen.getByText("101호 · 욕실 누수")).toBeTruthy(),
    )
    expect(screen.getByText("101호 · 현관문 손잡이")).toBeTruthy()
  })

  test("대상이 비었거나 받아 둔 목록에 없는 건은 이름 없이 호실만 보인다", async () => {
    setup([
      // 서버가 대상을 비운 줄(볼 수 없음·공유 중단 제한·지워진 대상, 06 NOTI-7)
      info("n1", "REPAIR_STARTED", null),
      // 화면 목록에 없는 건(공유 중단 뒤 안 보이는 건): 다른 경로로 이름을 불러오지 않아요
      info("n2", "REPAIR_STARTED", { kind: "REPAIR_CASE", id: "case-hidden" }),
    ])
    await waitFor(() => expect(screen.getAllByText("101호")).toHaveLength(2))
    expect(screen.queryByText(/욕실 누수|현관문 손잡이/)).toBeNull()
  })

  test("계정 알림에는 기록 이름이 없다", () => {
    expect(noticeRecordName({ roomId: "", repairId: "case-1" }, repairs)).toBe(
      undefined,
    )
  })
})

describe("알림을 열 때 처음 탭", () => {
  test("원인 설명 응답은 진행·이력, 수리비 이견은 수리비, 그 밖에는 정하지 않는다", () => {
    expect(noticeDetailTab("CAUSE_NOTE_ANSWERED")).toBe("progress")
    expect(noticeDetailTab("REPAIR_COST_DISPUTED")).toBe("money")
    expect(noticeDetailTab("DEFECT_DISPUTED")).toBeUndefined()
    expect(noticeDetailTab(undefined)).toBeUndefined()
  })
})
