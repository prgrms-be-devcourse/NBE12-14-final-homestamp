import { listMockRegions, searchMockRegions } from "./regions"
import type { HomeStampApi, Session } from "../types"
import type { MockStore } from "./store"
import type { Notice } from "@/data/demo"
import { ApiError } from "../errors"
import { canAccessRoom, sideOf } from "@/lib/workflows"
import { createMockRepairCases } from "./repair-cases"
import { createMockRoomParts } from "./parts"
import { createMockRecords } from "./records"
import { createMockAnswers } from "./answers"
import { mockAvailableActions } from "./available-actions"
import { mockDownloads } from "../downloads"
import { mockPhotoUploads } from "../photo-uploads"

// Mock API: 실제 서버처럼 비동기로 응답합니다. 테스트에서는 지연 없이 바로 응답해요.
const delay = () =>
  new Promise<void>((r) =>
    setTimeout(r, import.meta.env.MODE === "test" ? 0 : 120),
  )
export function createMockApi(store: MockStore): HomeStampApi {
  // 내 알림: 내가 연결된 호실에서, 그 호실의 내 측으로 온 알림만
  const mine =
    ({ accountId }: Session) =>
    (n: Notice) => {
      const r = store.getState().rooms.find((x) => x.id === n.roomId)
      const side = sideOf(r, accountId)
      return Boolean(r && side && side === n.to && canAccessRoom(r, side))
    }
  const repairCases = createMockRepairCases(store)
  return {
    mode: "mock",
    repairCases,
    answers: createMockAnswers(store, repairCases),
    parts: createMockRoomParts(store),
    records: createMockRecords(store),
    actions: mockAvailableActions,
    downloads: mockDownloads,
    photoUploads: mockPhotoUploads,
    async listRooms(s) {
      await delay()
      return store.getState().rooms.filter((r) => {
        const side = sideOf(r, s.accountId)
        return side && canAccessRoom(r, side)
      })
    },
    async listNotifications(s) {
      await delay()
      return store.getState().notices.filter(mine(s))
    },
    async readNotification(s, id) {
      await delay()
      const ok = mine(s)
      store.setState((d) => ({
        ...d,
        notices: d.notices.map((n) =>
          n.id === id && ok(n) ? { ...n, read: true } : n,
        ),
      }))
    },
    async searchRegions(q) {
      await delay()
      return searchMockRegions(q)
    },
    async listRegions(parent) {
      await delay()
      return listMockRegions(parent)
    },
    // 서버처럼 내 알림만 열어요. 목업 알림은 따로 통지 줄이 없어 알림 ID를 통지 ID로 쓰고, 열어도 읽음만 바꿔요
    async openMemberNotice(s, id) {
      await delay()
      const n = store.getState().notices.find((x) => x.id === id)
      if (!n || !n.roomId || !mine(s)(n))
        throw new ApiError({
          status: 404,
          code: "NOT_FOUND",
          detail: "찾을 수 없어요.",
        })
      store.setState((d) => ({
        ...d,
        notices: d.notices.map((x) => (x.id === id ? { ...x, read: true } : x)),
      }))
      const target =
        n.target ??
        (n.repairId
          ? { kind: "REPAIR_CASE", id: n.repairId }
          : { kind: "ROOM_RECORD", id: n.roomId })
      return { roomRecordId: n.roomId, target, batch: null }
    },
    // 목업 알림은 문자 통지 줄이 없어 열람할 것이 없어요
    async markRequestsShown() {
      await delay()
      return { viewed: 0 }
    },
    async readAllNotifications(s) {
      await delay()
      const ok = mine(s)
      store.setState((d) => ({
        ...d,
        notices: d.notices.map((n) => (ok(n) ? { ...n, read: true } : n)),
      }))
    },
  }
}
