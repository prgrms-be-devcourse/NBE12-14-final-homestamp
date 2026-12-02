import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { ApiProvider } from "../src/api"
import { createHttpApi } from "../src/api/http-api"
import { endpoints } from "../src/api/endpoints"
import type { SharingRoom } from "../src/api/auth"
import type { InAppNotificationBody } from "../src/api/http-notifications"
import type { ResumeSharingPreview } from "../src/api/sharing"
import type { Room } from "../src/data/demo"
import { resumableRooms } from "../src/lib/resumable-rooms"
import { RESUME_FAILED } from "../src/features/room/sharing-card"
import { NotificationsPage } from "../src/pages/notifications-page"
import { fakeServer } from "./support/fake-server"

// 정산 자동 마감 예고의 [다시 공유하기](#537). 보일지는 알림이 아니라 지금 서버 판단(공유 내역 availableActions)이고,
// 창·저장은 호실 홈과 같은 SharingButtons·resume을 써요(창 자체는 sharing-card.test가 봐요)
const sharing = (over: Partial<SharingRoom>): SharingRoom => ({
  roomId: "room-a",
  alias: "101호",
  region: { code: "1", sido: "서울", sigungu: null, dong: "역삼동" },
  roomStatus: "ENDED",
  mySide: "TENANT",
  myStatus: "SHARING_STOPPED",
  counterpartStatus: "CONNECTED",
  joinedAway: false,
  sharingStoppedAt: "2026-11-01T00:00:00Z",
  history: [],
  availableActions: ["resume-sharing"],
  ...over,
})
const notice = (
  id: string,
  roomRecordId: string,
  topic: string,
): InAppNotificationBody => ({
  id,
  kind: "SERVICE",
  topic,
  roomRecordId,
  target: null,
  createdAt: "2026-12-01T00:00:00Z",
  read: false,
})
const rooms = [
  { id: "room-a", name: "101호", server: { mySide: "TENANT" } },
  { id: "room-b", name: "202호", server: { mySide: "LANDLORD" } },
] as unknown as Room[]

function setup(
  notices: InAppNotificationBody[],
  load: () => Promise<SharingRoom[]>,
  resume = vi.fn(async () => true),
) {
  const server = fakeServer((method, path) =>
    method === "GET" && path === endpoints.notifications ? notices : undefined,
  )
  const loadPreview = vi.fn(async (): Promise<ResumeSharingPreview> => ({
    since: "2026-11-01T00:00:00Z",
    newRepairCases: 0,
    progressNotes: 1,
    photos: 0,
    recordCount: 1,
    settled: false,
  }))
  render(
    <ApiProvider api={createHttpApi(server.request)} accountId="m1">
      <NotificationsPage
        accountId="m1"
        rooms={rooms}
        version={0}
        onOpen={vi.fn()}
        resume={{
          load,
          actions: { loadPreview, stop: vi.fn(), resume },
        }}
      />
    </ApiProvider>,
  )
  return { resume, loadPreview }
}
const resumeButtons = () =>
  screen.queryAllByRole("button", { name: "다시 공유하기" })

describe("resumableRooms", () => {
  test("서버가 resume-sharing을 준 호실만, 정산 완료 호실은 빼요", () => {
    expect([
      ...resumableRooms([
        sharing({ roomId: "a" }),
        sharing({ roomId: "settled", roomStatus: "SETTLED" }),
        sharing({ roomId: "resumed", availableActions: ["stop-sharing"] }),
        sharing({ roomId: "none", availableActions: undefined }),
      ]).entries(),
    ]).toEqual([["a", "TENANT"]])
  })
})

describe("자동 마감 예고의 [다시 공유하기]", () => {
  test("다시 공유할 수 있는 호실의 자동 마감 예고에만 보여요", async () => {
    setup(
      [
        notice("n1", "room-a", "AUTOCLOSE_SOON"),
        notice("n2", "room-b", "AUTOCLOSE_SOON"),
        notice("n3", "room-a", "SHARING_STOPPED"),
      ],
      async () => [
        sharing({ roomId: "room-a" }),
        // 상대가 그만둔 호실: 나는 연결됨이라 서버가 resume-sharing을 주지 않아요
        sharing({
          roomId: "room-b",
          myStatus: "CONNECTED",
          availableActions: ["stop-sharing"],
        }),
      ],
    )
    await waitFor(() => expect(resumeButtons()).toHaveLength(1))
    // 그만두기는 알림에 붙이지 않아요
    expect(screen.queryByRole("button", { name: "공유 그만두기" })).toBeNull()
  })

  test("같은 호실 예고가 두 줄이어도 버튼은 하나예요", async () => {
    setup(
      [
        notice("n7", "room-a", "AUTOCLOSE_SOON"),
        notice("n30", "room-a", "AUTOCLOSE_SOON"),
      ],
      async () => [sharing({ roomId: "room-a" })],
    )
    await waitFor(() => expect(resumeButtons()).toHaveLength(1))
  })

  test("정산 완료 호실이거나 공유 내역을 받지 못하면 보이지 않아요", async () => {
    setup([notice("n1", "room-a", "AUTOCLOSE_SOON")], async () => [
      sharing({ roomId: "room-a", roomStatus: "SETTLED" }),
    ])
    await screen.findByText("정산이 곧 지금 상태 그대로 마감돼요")
    await new Promise((r) => setTimeout(r, 0))
    expect(resumeButtons()).toHaveLength(0)
  })

  test("받기에 실패해도 알림은 그대로이고 버튼만 없어요", async () => {
    setup([notice("n1", "room-a", "AUTOCLOSE_SOON")], async () => {
      throw new Error("down")
    })
    await screen.findByText("정산이 곧 지금 상태 그대로 마감돼요")
    await new Promise((r) => setTimeout(r, 0))
    expect(resumeButtons()).toHaveLength(0)
  })

  test("자동 마감 예고가 없으면 공유 내역을 받지 않아요", async () => {
    const load = vi.fn(async () => [sharing({})])
    setup([notice("n3", "room-a", "SHARING_STOPPED")], load)
    await screen.findByText(/공유를 그만뒀어요/)
    expect(load).not.toHaveBeenCalled()
  })

  test("저장과 다시 받기가 모두 실패하면 창이 실패 안내를 그대로 보이고 성공이라 하지 않아요", async () => {
    const load = vi
      .fn<() => Promise<SharingRoom[]>>()
      .mockResolvedValueOnce([sharing({ roomId: "room-a" })])
      .mockRejectedValue(new Error("down"))
    const resume = vi.fn(async () => false)
    setup([notice("n1", "room-a", "AUTOCLOSE_SOON")], load, resume)
    fireEvent.click(
      await screen.findByRole("button", { name: "다시 공유하기" }),
    )
    fireEvent.click(
      await screen.findByRole("button", { name: "동의하고 다시 공유하기" }),
    )
    await waitFor(() => expect(load).toHaveBeenCalledTimes(2))
    expect(await screen.findByText(RESUME_FAILED)).toBeTruthy()
    expect(
      screen.getByRole("button", { name: "동의하고 다시 공유하기" }),
    ).toBeTruthy()
    expect(screen.queryByText("다시 공유했어요.")).toBeNull()
  })

  test("알림 목록을 다시 받아도 자동 마감 예고 호실이 같으면 공유 내역을 다시 받지 않아요", async () => {
    const load = vi.fn(async () => [sharing({ roomId: "room-a" })])
    setup(
      [
        notice("n1", "room-a", "AUTOCLOSE_SOON"),
        notice("n2", "room-b", "AUTOCLOSE_SOON"),
      ],
      load,
    )
    await waitFor(() => expect(resumeButtons()).toHaveLength(1))
    fireEvent.click(screen.getAllByRole("button", { name: /기록 보기/ })[0])
    await new Promise((r) => setTimeout(r, 0))
    // 여러 호실도 GET /api/me/sharing 한 번이에요
    expect(load).toHaveBeenCalledTimes(1)
  })

  test("같은 창으로 다시 공유하고, 뒤에 지금 판단을 다시 받아 버튼이 사라져요", async () => {
    const load = vi
      .fn<() => Promise<SharingRoom[]>>()
      .mockResolvedValueOnce([sharing({ roomId: "room-a" })])
      .mockResolvedValue([
        sharing({
          roomId: "room-a",
          myStatus: "CONNECTED",
          availableActions: ["stop-sharing"],
        }),
      ])
    const { resume, loadPreview } = setup(
      [notice("n1", "room-a", "AUTOCLOSE_SOON")],
      load,
    )
    fireEvent.click(
      await screen.findByRole("button", { name: "다시 공유하기" }),
    )
    expect(loadPreview).toHaveBeenCalledWith("room-a")
    // 동의 창의 "함께 볼 사람"은 공유 내역의 내 측(세입자)으로 골라요
    expect(await screen.findByText(/집주인/)).toBeTruthy()
    fireEvent.click(
      await screen.findByRole("button", { name: "동의하고 다시 공유하기" }),
    )
    await waitFor(() => expect(resume).toHaveBeenCalledWith("room-a", 1))
    await waitFor(() => expect(resumeButtons()).toHaveLength(0))
    expect(load).toHaveBeenCalledTimes(2)
  })
})
