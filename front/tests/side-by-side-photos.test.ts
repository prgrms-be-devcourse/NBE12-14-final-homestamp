import { describe, expect, test } from "vitest"
import type { PartPhoto, SideBySidePart } from "../src/data/demo"
import { sideBySideRows } from "../src/lib/side-by-side-photos"

// F-11: 퇴거 나란히 보기에 입주·퇴거 부위 사진을 부위 ID로 맞춰요(06 4-7, 03 H "부위 사진")
const part = (
  roomPartId: string,
  over: Partial<SideBySidePart> = {},
): SideBySidePart => ({
  roomPartId,
  partName: roomPartId,
  mark: null,
  moveInItemIds: [],
  repairCaseIds: [],
  moveOutItemIds: [],
  ...over,
})
const photo = (
  id: string,
  kind: "in" | "out",
  roomPartId?: string,
  roomId = "room-a",
): PartPhoto => ({
  id,
  roomId,
  kind,
  zone: `${roomPartId ?? "옛"} 부위`,
  roomPartId,
  title: "부위 사진",
  description: "",
  photos: ["thumb"],
  author: "임차인",
  recordedAt: "",
})

describe("sideBySideRows", () => {
  test("서버 줄의 부위에 입주·퇴거 부위 사진을 나눠 붙이고 순서·표시는 그대로예요", () => {
    const rows = sideBySideRows(
      [
        part("wall", { mark: "PREEXISTING", moveInItemIds: ["in-item"] }),
        part("door"),
      ],
      [
        photo("p1", "in", "wall"),
        photo("p2", "out", "wall"),
        photo("p3", "out", "door"),
      ],
      "room-a",
    )
    expect(rows.map((r) => r.roomPartId)).toEqual(["wall", "door"])
    expect(rows[0].mark).toBe("PREEXISTING")
    expect(rows[0].moveInItemIds).toEqual(["in-item"])
    expect(rows[0].moveInPhotos.map((p) => p.id)).toEqual(["p1"])
    expect(rows[0].moveOutPhotos.map((p) => p.id)).toEqual(["p2"])
    expect(rows[1].moveInPhotos).toEqual([])
    expect(rows[1].moveOutPhotos.map((p) => p.id)).toEqual(["p3"])
  })

  test("부위 사진만 있는 부위는 서버 줄 뒤에 표시 없이 한 줄만 더해요", () => {
    const rows = sideBySideRows(
      [part("wall")],
      [
        photo("p1", "in", "sink"),
        photo("p2", "out", "sink"),
        photo("p3", "out", "floor"),
      ],
      "room-a",
    )
    expect(rows.map((r) => r.roomPartId)).toEqual(["wall", "sink", "floor"])
    expect(rows[1]).toMatchObject({
      partName: "sink 부위",
      mark: null,
      repairCaseIds: [],
    })
    expect(rows[1].moveInPhotos.map((p) => p.id)).toEqual(["p1"])
    expect(rows[1].moveOutPhotos.map((p) => p.id)).toEqual(["p2"])
  })

  test("다른 호실 사진과 부위 ID가 없는 이전 기록은 붙이지 않아요", () => {
    const rows = sideBySideRows(
      [part("wall")],
      [photo("other", "in", "wall", "room-b"), photo("old", "out")],
      "room-a",
    )
    expect(rows).toHaveLength(1)
    expect(rows[0].moveInPhotos).toEqual([])
    expect(rows[0].moveOutPhotos).toEqual([])
  })

  test("서버 줄도 부위 사진도 없으면 빈 목록이에요", () => {
    expect(sideBySideRows([], [], "room-a")).toEqual([])
  })
})
