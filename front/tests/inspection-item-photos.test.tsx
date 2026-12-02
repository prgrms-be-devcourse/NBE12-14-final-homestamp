import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react"
import { describe, expect, test, vi } from "vitest"
import { ApiProvider } from "../src/api"
import { endpoints } from "../src/api/endpoints"
import type { HttpRequest } from "../src/api/http-client"
import { createHttpRecords } from "../src/api/http-records"
import {
  inspectionFromDetail,
  inspectionPhotoIdsOf,
  type InspectionDetailBody,
  type InspectionItemBody,
} from "../src/api/http-inspection-view"
import type { ServerPhotoCard } from "../src/api/http-repair-view"
import { erasePhotoRequest, post } from "../src/api/records"
import * as photoFiles from "../src/lib/photos"
import { UNAVAILABLE_PHOTO } from "../src/lib/photos"
import { InspectionItemCorrections } from "../src/features/inspection/inspection-corrections"
import { fakeApi } from "./support/fake-server"
import { createDemo } from "./support/demo"

// 점검 항목 사진 보기와 사진 행동(06 4-5 PHO-3·9, 4-7 items.photos, #733)
const ROOM = "302"
const INSPECTION = "0193a000-0000-7000-8000-000000000001"

const card = (patch: Partial<ServerPhotoCard>): ServerPhotoCard => ({
  id: "p1",
  stage: "BEFORE",
  uploadedBy: "LANDLORD",
  sortOrder: 0,
  createdAt: "2026-11-20T01:00:00Z",
  hiddenOnLink: false,
  markedWrongAt: null,
  erased: null,
  availableActions: [],
  ...patch,
})
const item = (photos: ServerPhotoCard[]): InspectionItemBody => ({
  id: "item-1",
  status: "PENDING",
  addedBy: "LANDLORD",
  addedAfterLock: false,
  addedAfterEnd: false,
  createdAt: "2026-11-20T01:00:00Z",
  version: {
    no: 1,
    roomPartId: "part-1",
    partName: "욕실 타일",
    description: "금이 가 있어요",
  },
  photos,
  nextRerequestAt: null,
  availableActions: [],
})
const detail = (
  photos: ServerPhotoCard[],
  mySide: "TENANT" | "LANDLORD" = "LANDLORD",
): InspectionDetailBody => ({
  id: INSPECTION,
  roomRecordId: ROOM,
  kind: "MOVE_IN",
  status: "REQUESTED",
  mySide,
  authorSide: "LANDLORD",
  late: false,
  lockedAt: null,
  lockReason: null,
  createdAt: "2026-11-20T00:00:00Z",
  asOf: null,
  items: [item(photos)],
  counterpartCanRequestAt: "2026-11-27T00:00:00Z",
  availableActions: [],
})

describe("점검 상세의 항목 사진을 화면 값으로 옮겨요", () => {
  test("sortOrder 순으로 썸네일 주소를 붙이고, 주소가 없으면 불러오지 못함, 지운 사진은 흔적이에요", () => {
    const { items } = inspectionFromDetail(
      detail([
        card({ id: "p-b", sortOrder: 1 }),
        card({ id: "p-a", sortOrder: 0 }),
        card({
          id: "p-c",
          sortOrder: 2,
          erased: {
            side: "LANDLORD",
            at: "2026-11-21T00:00:00Z",
            reason: "PRIVACY",
          },
        }),
      ]),
      new Map([["p-a", "https://cdn/p-a"]]),
    )
    const [i] = items
    expect(i.photos[0]).toBe("https://cdn/p-a")
    expect(i.photos[1]).toBe(UNAVAILABLE_PHOTO)
    expect(i.photos[2]).not.toBe(UNAVAILABLE_PHOTO)
    // 지운 사진은 행동이 없어 서버 값에서 빠져요
    expect(Object.keys(i.serverPhotos ?? {})).toEqual(["0", "1"])
    expect(i.serverPhotos?.["0"]?.id).toBe("p-a")
  })

  test("숨김·잘못 올림 표시는 서버 값 그대로, 행동은 화면이 아는 것만(지우기 포함)", () => {
    const { items } = inspectionFromDetail(
      detail([
        card({
          id: "p-a",
          hiddenOnLink: true,
          markedWrongAt: "2026-11-21T00:00:00Z",
          availableActions: [
            "show-on-link",
            "unmark-wrong",
            "erase",
            "redact-later",
          ],
        }),
        card({ id: "p-b", sortOrder: 1, uploadedBy: "TENANT" }),
      ]),
    )
    const [i] = items
    expect(i.hiddenPhotos).toEqual(["0"])
    expect(i.wrongPhotos).toEqual([0])
    expect(i.serverPhotos?.["0"]).toEqual({
      id: "p-a",
      mine: true,
      availableActions: ["show-on-link", "unmark-wrong", "erase"],
    })
    expect(i.serverPhotos?.["1"]?.mine).toBe(false)
  })

  test("주소를 받을 사진은 지운 사진을 빼고 한 번씩만이에요", () => {
    const b = detail([
      card({ id: "p-a" }),
      card({
        id: "p-x",
        erased: { side: "LANDLORD", at: "2026-11-21T00:00:00Z", reason: "" },
      }),
    ])
    b.items.push({ ...item([card({ id: "p-a" })]), id: "item-2" })
    expect(inspectionPhotoIdsOf(b)).toEqual(["p-a"])
  })

  test("호실을 받을 때 점검 사진 썸네일을 view-urls로 받아 붙여요", async () => {
    const calls: { method: string; path: string; body?: unknown }[] = []
    const request = (async (
      method: string,
      path: string,
      o?: { body?: unknown },
    ) => {
      calls.push({ method, path, body: o?.body })
      if (path === endpoints.photoViewUrls)
        return { items: [{ photoId: "p-a", url: "https://cdn/p-a" }] }
      if (path.startsWith(`${endpoints.rooms}?`))
        return { items: [], nextCursor: null }
      if (path === endpoints.room(ROOM))
        return {
          id: ROOM,
          alias: "302호",
          region: {
            code: "1",
            sido: "서울",
            sigungu: "마포구",
            dong: "연남동",
          },
          moveInDate: "2026-03-01",
          status: "LIVING",
          mySide: "LANDLORD",
          createdBySide: "LANDLORD",
          myStatus: "CONNECTED",
          counterpartStatus: "CONNECTED",
          joinedAway: false,
          asOf: null,
          createdAt: "2026-11-01T00:00:00Z",
          availableActions: [],
        }
      if (path.startsWith(endpoints.repairCases(ROOM)))
        return { asOf: null, mySide: "LANDLORD", items: [], nextCursor: null }
      if (path === endpoints.timeline(ROOM))
        return {
          mySide: "LANDLORD",
          asOf: null,
          items: [
            {
              id: "a-1",
              at: "2026-11-20T00:00:00Z",
              type: "START_INSPECTION",
              side: "LANDLORD",
              target: { kind: "INSPECTION", id: INSPECTION },
              reason: null,
              payload: { kind: "MOVE_IN" },
              photos: [],
            },
          ],
        }
      if (path === endpoints.inspection(INSPECTION))
        return detail([card({ id: "p-a" })])
      if (path === endpoints.notifications) return []
      if (path === endpoints.invitations) return []
      throw new Error(`모르는 주소: ${path}`)
    }) as HttpRequest
    const records = createHttpRecords(request)

    await records.loadRoom({ accountId: "dev-landlord" }, ROOM)

    expect(calls.find((c) => c.path === endpoints.photoViewUrls)?.body).toEqual(
      { photoIds: ["p-a"], variant: "THUMB" },
    )
    expect(records.getSnapshot().inspections[0].photos).toEqual([
      "https://cdn/p-a",
    ])
  })
})

describe("점검 사진 관리 버튼은 서버가 준 행동으로만 그리고 서버 사진 ID로 보내요", () => {
  const show = (
    photos: ServerPhotoCard[],
    o: { readOnly?: boolean; body?: Partial<InspectionDetailBody> } = {},
  ) => {
    const { items } = inspectionFromDetail(
      { ...detail(photos), ...o.body },
      new Map(),
    )
    const [i] = items
    const db = createDemo()
    db.inspections.push(i)
    const onAct = vi.fn()
    render(
      <ApiProvider api={fakeApi()} accountId="dev-landlord">
        <InspectionItemCorrections
          i={i}
          db={db}
          role="임대인"
          readOnly={o.readOnly ?? false}
          onAct={onAct}
          actions={[]}
          correctionActionsOf={() => []}
        />
      </ApiProvider>,
    )
    if (screen.queryByText("사진 관리"))
      fireEvent.click(screen.getByText("사진 관리"))
    return onAct
  }

  test("잘못 올림 표시는 서버 사진 ID로 보내고, [개인정보로 가리기]는 없어요", () => {
    const onAct = show([card({ id: "p-a", availableActions: ["mark-wrong"] })])
    expect(
      screen.queryByRole("button", { name: /개인정보로 가리기/ }),
    ).toBeNull()
    expect(screen.queryByRole("button", { name: /지우기/ })).toBeNull()
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "잘못 올린 사진 표시" }))
    expect(onAct.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-a", "mark-wrong")),
    ])
  })

  test("표시된 사진은 [표시 떼기]로 unmark-wrong을 보내요", () => {
    const onAct = show([
      card({
        id: "p-a",
        markedWrongAt: "2026-11-21T00:00:00Z",
        availableActions: ["unmark-wrong"],
      }),
    ])
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "표시 떼기" }))
    expect(onAct.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-a", "unmark-wrong")),
    ])
  })

  test("서버가 행동을 주지 않으면 잘못 올림 표시를 고를 수 없고 링크 숨김 버튼도 없어요", () => {
    show([card({ id: "p-a", availableActions: [] })])
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
    expect(
      (
        screen.getByRole("button", {
          name: "잘못 올린 사진 표시",
        }) as HTMLButtonElement
      ).disabled,
    ).toBe(true)
    expect(screen.queryByRole("button", { name: "링크에서 숨김" })).toBeNull()
  })

  test("링크 숨김·다시 공개도 서버가 주면 서버 사진 ID로 보내요", () => {
    const onAct = show([
      card({ id: "p-a", availableActions: ["hide-on-link"] }),
      card({
        id: "p-b",
        sortOrder: 1,
        hiddenOnLink: true,
        availableActions: ["show-on-link"],
      }),
    ])
    fireEvent.click(screen.getByRole("button", { name: "링크에서 숨김" }))
    fireEvent.click(screen.getByRole("button", { name: "다시 공개" }))
    expect(onAct.mock.calls.map((c) => c[0])).toEqual([
      post(endpoints.photoAction("p-a", "hide-on-link")),
      post(endpoints.photoAction("p-b", "show-on-link")),
    ])
  })

  test("[지우기]는 서버가 erase를 준 사진만 골라, 확인 뒤 한 장씩 서버 사진 ID로 보내요", () => {
    const onAct = show([
      card({ id: "p-a", availableActions: ["mark-wrong", "erase"] }),
      card({ id: "p-b", sortOrder: 1, availableActions: ["mark-wrong"] }),
      card({ id: "p-c", sortOrder: 2, availableActions: ["erase"] }),
    ])
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 2 선택" }))
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 3 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    // 되돌릴 수 없다고 한 번 더 묻고(08 5-4), erase를 받지 못한 사진 2는 빠져요
    expect(screen.getByText("사진 1, 사진 3")).toBeTruthy()
    expect(onAct).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole("button", { name: "2장 지우기" }))
    expect(onAct.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-a", "erase")),
      post(endpoints.photoAction("p-c", "erase")),
    ])
  })

  test("서버가 erase를 준 사진이 없으면 [지우기]를 그리지 않아요", () => {
    show([card({ id: "p-a", availableActions: ["mark-wrong"] })])
    expect(screen.queryByRole("button", { name: /지우기/ })).toBeNull()
  })

  test("읽기 전용 점검 사진도 가린 사본을 읽어 원본의 지우기 요청에 함께 보내요", async () => {
    const file = new File(["copy"], "copy.png", { type: "image/png" })
    const read = vi
      .spyOn(photoFiles, "readPhotos")
      .mockResolvedValue(["redacted-data"])
    // jsdom에서 change로 주입한 파일은 폼에서 새로 만든 FormData로 옮겨지지 않아요.
    const formGet = FormData.prototype.get
    const get = vi
      .spyOn(FormData.prototype, "get")
      .mockImplementation(function (this: FormData, name) {
        return name === "redacted" ? file : formGet.call(this, name)
      })
    try {
      const onAct = show(
        [
          card({
            id: "p-a",
            redactedFromPhotoId: "p-original",
            availableActions: ["erase"],
          }),
        ],
        { readOnly: true },
      )
      expect(screen.getByText("가린 사본")).toBeTruthy()
      fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
      fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
      const dialog = within(screen.getByRole("dialog"))
      expect(dialog.getByLabelText(/개인정보를 가린 사본/)).toBeTruthy()
      fireEvent.click(dialog.getByRole("button", { name: "지우기" }))
      await waitFor(() =>
        expect(onAct.mock.calls[0]?.[0]).toEqual([
          erasePhotoRequest("p-a", "redacted-data"),
        ]),
      )
      expect(read).toHaveBeenCalledWith([file])
    } finally {
      get.mockRestore()
      read.mockRestore()
    }
  })

  test("잠긴 점검도 사진 관리는 그대로이고, 서버가 준 erase로 지워요(PHO-5c)", () => {
    const onAct = show([card({ id: "p-a", availableActions: ["erase"] })], {
      body: {
        status: "LOCKED",
        lockedAt: "2026-11-27T00:00:00Z",
        lockReason: "ALL_RESOLVED",
      },
    })
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    fireEvent.click(
      within(screen.getByRole("dialog")).getByRole("button", {
        name: "지우기",
      }),
    )
    expect(onAct.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-a", "erase")),
    ])
  })

  // 정산 완료·합류 전 기록(readOnly)에서도 개인정보 사진 지우기는 돼요(06 PHO-5c, #779)
  test("읽기 전용 기록은 erase를 받은 내 사진만 나오고 [지우기]만 그려요", () => {
    const onAct = show(
      [
        card({
          id: "p-a",
          hiddenOnLink: true,
          availableActions: ["show-on-link", "mark-wrong", "erase"],
        }),
        card({ id: "p-b", sortOrder: 1, availableActions: ["mark-wrong"] }),
      ],
      { readOnly: true },
    )
    expect(screen.queryByRole("button", { name: "다시 공개" })).toBeNull()
    expect(
      screen.queryByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeNull()
    expect(screen.queryByRole("checkbox", { name: "사진 2 선택" })).toBeNull()
    fireEvent.click(screen.getByRole("checkbox", { name: "사진 1 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    fireEvent.click(
      within(screen.getByRole("dialog")).getByRole("button", {
        name: "지우기",
      }),
    )
    expect(onAct.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-a", "erase")),
    ])
  })

  test("읽기 전용 기록에서 erase를 받은 사진이 없으면 사진 관리를 열지 않아요", () => {
    show([card({ id: "p-a", availableActions: ["mark-wrong"] })], {
      readOnly: true,
    })
    expect(screen.queryByText("사진 관리")).toBeNull()
  })

  test("상대가 올린 사진·지운 사진은 사진 관리에 나오지 않아요", () => {
    show([
      card({ id: "p-a", uploadedBy: "TENANT", availableActions: [] }),
      card({
        id: "p-b",
        sortOrder: 1,
        erased: { side: "LANDLORD", at: "2026-11-21T00:00:00Z", reason: "" },
      }),
    ])
    expect(screen.queryByText("사진 관리")).toBeNull()
  })
})
