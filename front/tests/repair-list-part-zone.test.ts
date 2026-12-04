import { describe, expect, it } from "vitest"
import {
  repairFromListItem,
  type RepairCaseListItemBody,
} from "../src/api/http-repair-view"
import { createHttpRecords } from "../src/api/http-records"
import { endpoints } from "../src/api/endpoints"
import { fakeServer, room302, ROOM_302 } from "./support/fake-server"
import { planArea } from "../src/lib/plan-area"
import type { RoomPart } from "../src/lib/room-parts"

// #916: 목록 줄에 부위 ID가 없어 화면이 부위 이름을 구역 자리에 넣었고, 평면도가 '설비·기타'로 보냈어요.
// 이제 상세처럼 부위 ID로 부위 목록의 구역을 찾아요. 이름으로 구역을 추정하지 않아요
const part = (id: string, zone: string, name: string): RoomPart => ({
  id,
  zone,
  name,
  enabled: true,
  hidden: false,
  toggleable: false,
})
const parts = [
  part("p-room-floor", "방", "바닥"),
  part("p-door-floor", "현관", "바닥"),
  part("p-bath-wall", "욕실", "벽·타일"),
  part("p-cabinet", "주방", "수납장"), // 사용자가 더한 부위도 같은 목록에 있어요
]
const line = (content: RepairCaseListItemBody["content"]) =>
  ({
    id: "c1",
    registeredBy: "TENANT",
    createdAt: "2026-12-03T00:00:00Z",
    content,
    status: "NOT_STARTED",
    lastActionAt: "2026-12-03T00:00:00Z",
    closeRequestedBy: null,
    closedBy: null,
    defect: { ack: "PENDING" },
    money: { status: "UNDECIDED" },
    waiting: [],
    coverPhotoId: null,
  }) as unknown as RepairCaseListItemBody

describe("수리 건 목록 줄의 구역", () => {
  it("같은 이름(바닥)이 여러 구역에 있어도 부위 ID로 제 구역을 찾는다", () => {
    const room = repairFromListItem(
      line({ no: 1, roomPartId: "p-room-floor", partName: "바닥", title: "a" }),
      "r1",
      new Map(),
      parts,
    )
    const door = repairFromListItem(
      line({ no: 1, roomPartId: "p-door-floor", partName: "바닥", title: "b" }),
      "r1",
      new Map(),
      parts,
    )
    expect([room.zone, door.zone]).toEqual(["방 · 바닥", "현관 · 바닥"])
    expect([planArea(room.zone), planArea(door.zone)]).toEqual(["방", "현관"])
    expect(room.roomPartId).toBe("p-room-floor")
  })

  it("고장 났던 이름(수납장·벽·타일)도 구역으로 평면도에 들어간다", () => {
    const zones = ["p-cabinet", "p-bath-wall"].map(
      (id) =>
        repairFromListItem(
          line({ no: 1, roomPartId: id, partName: "x", title: "t" }),
          "r1",
          new Map(),
          parts,
        ).zone,
    )
    expect(zones.map(planArea)).toEqual(["주방", "욕실"])
  })

  it("부위 ID가 없거나(이 칸 전의 서버) 목록에서 못 찾거나 목록을 받지 못하면 서버의 부위 이름 그대로다", () => {
    const old = repairFromListItem(
      line({ no: 1, partName: "바닥", title: "t" }),
      "r1",
      new Map(),
      parts,
    )
    const unknown = repairFromListItem(
      line({ no: 1, roomPartId: "gone", partName: "바닥", title: "t" }),
      "r1",
      new Map(),
      parts,
    )
    const noList = repairFromListItem(
      line({ no: 1, roomPartId: "p-room-floor", partName: "바닥", title: "t" }),
      "r1",
    )
    expect([old.zone, unknown.zone, noList.zone]).toEqual([
      "바닥",
      "바닥",
      "바닥",
    ])
    // 이름으로 추정하지 않으니 평면도에서는 지금처럼 '기타'예요
    expect(planArea(old.zone)).toBe("기타")
  })
})

describe("호실 받기", () => {
  it("부위 목록은 호실마다 한 번만 받아 수리 건 줄마다 다시 부르지 않는다", async () => {
    const server = fakeServer((method, path, body) => {
      if (method !== "GET") return undefined
      if (path === endpoints.roomParts(ROOM_302)) return { asOf: null, parts }
      if (path.startsWith(endpoints.repairCases(ROOM_302)))
        return {
          asOf: null,
          mySide: "TENANT",
          nextCursor: null,
          items: [
            line({
              no: 1,
              roomPartId: "p-room-floor",
              partName: "바닥",
              title: "a",
            }),
            line({
              no: 1,
              roomPartId: "p-door-floor",
              partName: "바닥",
              title: "b",
            }),
          ].map((b, i) => ({ ...b, id: `c${i}` })),
        }
      return room302(method, path, body)
    })
    const records = createHttpRecords(server.request)
    await records.load({ accountId: "me" })
    expect(
      server.calls.filter((c) => c.path === endpoints.roomParts(ROOM_302)),
    ).toHaveLength(1)
    expect(
      records
        .getSnapshot()
        .repairs.filter((r) => r.roomId === ROOM_302)
        .map((r) => r.zone)
        .sort(),
    ).toEqual(["방 · 바닥", "현관 · 바닥"])
  })
})
