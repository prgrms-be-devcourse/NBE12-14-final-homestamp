import { fireEvent, render, screen, within } from "@testing-library/react"
import { describe, expect, test, vi } from "vitest"
import { isConnected } from "../src/api/connected"
import { endpoints } from "../src/api/endpoints"
import { ApiError } from "../src/api/errors"
import type { HttpRequest } from "../src/api/http-client"
import { createHttpRecords } from "../src/api/http-records"
import {
  repairFromDetail,
  type RepairCaseDetailBody,
} from "../src/api/http-repair-view"
import type { ServerPhotoCard } from "../src/api/http-photo-view"
import {
  erasePhotoRequest,
  photoIdIn,
  photoIdOf,
  post,
  type RecordChange,
  type RecordRequest,
} from "../src/api/records"
import type { Repair } from "../src/data/demo"
import { erasedPhotoText } from "../src/lib/photos"
import { PhotoVisibility } from "../src/features/repair/repair-records"
import { hasErasablePhoto } from "../src/features/repair/record-photos"
import { ApiProvider } from "../src/api"
import { RepairDetailPage } from "../src/pages/repair-detail-page"
import { createDemo } from "./support/demo"
import { fakeApi } from "./support/fake-server"

// 수리 건 사진의 링크 숨김·잘못 올림 표시(06 4-5 PHO-3·9, #543)와 개인정보 사진 지우기(PHO-5)를 서버에 연결
const card = (patch: Partial<ServerPhotoCard>): ServerPhotoCard => ({
  id: "p1",
  stage: "BEFORE",
  uploadedBy: "TENANT",
  sortOrder: 0,
  createdAt: "2026-11-25T16:30:00Z",
  hiddenOnLink: false,
  markedWrongAt: null,
  erased: null,
  availableActions: [],
  ...patch,
})
const body = (photos: ServerPhotoCard[]): RepairCaseDetailBody => ({
  id: "c1",
  roomRecordId: "r1",
  mySide: "TENANT",
  registeredBy: "TENANT",
  status: "NOT_STARTED",
  closeRequestedBy: null,
  closedBy: null,
  closeObjection: null,
  solo: false,
  createdAt: "2026-11-25T16:30:00Z",
  asOf: null,
  content: {
    no: 1,
    roomPartId: "part-1",
    partName: "세면대",
    title: "수전에서 물이 새요",
    description: null,
  },
  defect: { ack: "PENDING", nextRerequestAt: null },
  money: { status: "UNDECIDED" },
  photos,
  causeNotes: [],
  progressNotes: [],
  availableActions: [],
})

describe("사진 카드의 서버 값을 화면 모델로 옮겨요", () => {
  test("수리 전 사진마다 화면 키(b:순번)로 서버 ID·내 사진인지·행동을 두고, 숨김·잘못 올림은 서버 값 그대로", () => {
    const { repair } = repairFromDetail(
      body([
        card({
          id: "p-wrong",
          sortOrder: 2,
          stage: "EVIDENCE",
          markedWrongAt: "2026-11-26T00:00:00Z",
          availableActions: ["hide-on-link", "unmark-wrong"],
        }),
        card({
          id: "p-hidden",
          sortOrder: 0,
          hiddenOnLink: true,
          availableActions: ["show-on-link", "mark-wrong", "erase"],
        }),
        card({
          id: "p-erased",
          sortOrder: 1,
          erased: {
            side: "TENANT",
            at: "2026-11-26T00:00:00Z",
            reason: "PRIVACY",
          },
        }),
      ]),
    )
    expect(repair.serverPhotos).toEqual({
      "b:0": {
        id: "p-hidden",
        mine: true,
        availableActions: ["show-on-link", "mark-wrong", "erase"],
      },
      // 지운 사진(b:1)은 행동이 없어 두지 않아요
      "b:2": {
        id: "p-wrong",
        mine: true,
        availableActions: ["hide-on-link", "unmark-wrong"],
      },
    })
    expect(repair.hiddenPhotos).toEqual(["b:0"])
    expect(repair.wrongPhotos).toEqual([2])
  })

  test("상대가 올린 사진은 내 사진이 아니에요. 숨김·표시가 없으면 칸을 두지 않아요", () => {
    const { repair } = repairFromDetail(
      body([card({ id: "p-other", uploadedBy: "LANDLORD" })]),
    )
    expect(repair.serverPhotos).toEqual({
      "b:0": { id: "p-other", mine: false, availableActions: [] },
    })
    expect(repair.hiddenPhotos).toBeUndefined()
    expect(repair.wrongPhotos).toBeUndefined()
  })

  test("사진 주소에는 서버 사진 ID를 쓰고, 서버 값이 없는 목업은 자리표를 써요", () => {
    const { repair } = repairFromDetail(body([card({ id: "p-1" })]))
    expect(photoIdIn(repair, "b:0")).toBe("p-1")
    const mock = { id: "c1", photos: ["a.jpg"] } as Repair
    expect(photoIdIn(mock, "b:0")).toBe(photoIdOf("c1", "b:0"))
  })

  test("사진 행동 다섯 가지(지우기 포함)를 서버로 보내요", () => {
    for (const a of [
      "hide-on-link",
      "show-on-link",
      "mark-wrong",
      "unmark-wrong",
      "erase",
    ])
      expect(isConnected("POST", `/api/photos/p1/${a}`)).toBe(true)
  })

  test("화면이 모르는 행동 이름은 빼요", () => {
    const { repair } = repairFromDetail(
      body([card({ id: "p-1", availableActions: ["erase", "redact-later"] })]),
    )
    expect(repair.serverPhotos?.["b:0"]?.availableActions).toEqual(["erase"])
  })
})

describe("내 사진 관리 버튼은 서버가 준 행동으로만 그려요", () => {
  const show = (photos: ServerPhotoCard[], readOnly = false) => {
    const onAction = vi.fn<(request: RecordRequest) => void>()
    const { repair } = repairFromDetail(body(photos), new Map())
    render(
      <PhotoVisibility
        r={repair}
        role="임차인"
        onAction={onAction}
        readOnly={readOnly}
      />,
    )
    fireEvent.click(screen.getByText("내 사진 관리"))
    return onAction
  }

  test("숨길 수 있으면 [링크에서 숨김]을 보이고, 누르면 서버 사진 ID로 보내요", () => {
    const onAction = show([
      card({ id: "p-1", availableActions: ["hide-on-link", "mark-wrong"] }),
    ])
    fireEvent.click(screen.getByRole("button", { name: "링크에서 숨김" }))
    expect(onAction.mock.calls[0][0]).toEqual(
      post(endpoints.photoAction("p-1", "hide-on-link")),
    )
  })

  test("숨긴 사진은 [다시 공개]로 보여요", () => {
    show([
      card({
        id: "p-1",
        hiddenOnLink: true,
        availableActions: ["show-on-link"],
      }),
    ])
    expect(screen.getByRole("button", { name: "다시 공개" })).toBeTruthy()
    expect(screen.getByText("링크에서 숨김")).toBeTruthy()
  })

  test("서버가 행동을 주지 않으면 버튼을 그리지 않아요(잘못 올림 표시도 못 골라요)", () => {
    show([card({ id: "p-1", availableActions: [] })])
    expect(screen.queryByRole("button", { name: "링크에서 숨김" })).toBeNull()
    expect(
      screen.queryByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeNull()
  })

  test("수리 후 사진의 관리 요청도 서버 사진 ID로 보낸다", () => {
    const onAction = show([
      card({
        id: "after-id",
        stage: "AFTER",
        availableActions: ["hide-on-link"],
      }),
    ])
    expect(screen.getByText("수리 후 1")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "링크에서 숨김" }))
    expect(onAction.mock.calls[0][0]).toEqual(
      post(endpoints.photoAction("after-id", "hide-on-link")),
    )
  })

  test("읽기 전용 기록에서는 서버가 허용한 내 사진 지우기만 제공한다", () => {
    show(
      [
        card({
          stage: "AFTER",
          availableActions: ["erase", "hide-on-link", "mark-wrong"],
        }),
      ],
      true,
    )
    expect(screen.getByRole("button", { name: "사진 지우기" })).toBeTruthy()
    expect(screen.queryByRole("button", { name: "링크에서 숨김" })).toBeNull()
    expect(
      screen.queryByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeNull()
  })

  test("사진 관리에서 개인정보 조건을 안내하고, 확인 창을 거쳐 서버 사진 ID로 지워요", () => {
    const onAction = show([
      card({ id: "p-1", availableActions: ["erase"] }),
      card({ id: "p-2", sortOrder: 1, availableActions: ["mark-wrong"] }),
    ])
    const erase = screen.getByRole("button", {
      name: "사진 지우기",
      description: "개인정보가 포함된 사진만 지울 수 있어요.",
    }) as HTMLButtonElement
    expect(
      screen.getByText("개인정보가 포함된 사진만 지울 수 있어요."),
    ).toBeTruthy()
    expect(
      screen.getByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeTruthy()
    // 고르기 전에는 누를 수 없어요
    expect(erase.disabled).toBe(true)
    fireEvent.click(screen.getByRole("checkbox", { name: "전체 선택" }))
    expect(erase.disabled).toBe(false)
    fireEvent.click(erase)
    // 서버가 지우기를 준 사진(p-1)만 지워요
    expect(screen.getByText("이 사진을 지울까요?")).toBeTruthy()
    expect(
      screen.getByText("사진 파일만 지워요. 되돌릴 수 없어요."),
    ).toBeTruthy()
    expect(screen.getByText(/지운 흔적\(지운 측·시각\)은 남아요/)).toBeTruthy()
    expect(onAction).not.toHaveBeenCalled()
    const dialog = screen.getByRole("dialog")
    fireEvent.click(within(dialog).getByRole("button", { name: "지우기" }))
    expect(onAction.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-1", "erase")),
    ])
  })

  test("서버가 지우기를 주지 않으면 사진 지우기 버튼과 개인정보 안내를 숨겨요", () => {
    show([card({ id: "p-1", availableActions: ["mark-wrong"] })])
    expect(screen.queryByRole("button", { name: "사진 지우기" })).toBeNull()
    expect(
      screen.queryByText("개인정보가 포함된 사진만 지울 수 있어요."),
    ).toBeNull()
    expect(
      screen.queryByRole("button", { name: "개인정보로 가리기" }),
    ).toBeNull()
  })

  test("지운 사진은 내 사진 관리에서 빠지고, 사진 자리에는 측·시각 흔적을 그려요", () => {
    const { repair } = repairFromDetail(
      body([
        card({
          id: "p-1",
          erased: {
            side: "TENANT",
            at: "2026-11-30T15:30:00Z",
            reason: "PRIVACY",
          },
        }),
      ]),
    )
    expect(repair.serverPhotos).toEqual({})
    const svg = decodeURIComponent(repair.photos[0])
    expect(svg).toContain("개인정보 때문에 지운 사진")
    // 한국 시각으로 12월 1일
    expect(svg).toContain("세입자 · 12월 1일")
  })

  test("상대가 올린 사진은 내 사진 관리에 없어요", () => {
    show([
      card({
        id: "p-1",
        uploadedBy: "LANDLORD",
        availableActions: ["hide-on-link"],
      }),
    ])
    expect(screen.getByText("내가 올린 사진이 없어요.")).toBeTruthy()
  })
})

describe("사진 행동 보내기(http-records)", () => {
  const ROOM = "r1"
  const roomDetail = {
    id: ROOM,
    alias: "302호",
    region: {
      code: "1144012400",
      sido: "서울특별시",
      sigungu: "마포구",
      dong: "연남동",
    },
    moveInDate: "2026-03-01",
    status: "LIVING",
    mySide: "TENANT",
    createdBySide: "TENANT",
    myStatus: "CONNECTED",
    counterpartStatus: "CONNECTED",
    joinedAway: false,
    asOf: null,
    createdAt: "2026-11-01T00:00:00Z",
    availableActions: [],
  }
  const s = { accountId: "dev-tenant" }
  function fakeServer(fail?: ApiError) {
    const calls: { method: string; path: string }[] = []
    const request = (async (method: string, path: string) => {
      calls.push({ method, path })
      if (method === "POST") {
        if (fail) throw fail
        return undefined
      }
      if (path.startsWith(`${endpoints.rooms}?`))
        return {
          items: [{ ...roomDetail, nextStep: "NONE" }],
          nextCursor: null,
        }
      if (path === endpoints.room(ROOM)) return roomDetail
      if (path.startsWith(endpoints.repairCases(ROOM)))
        return { asOf: null, mySide: "TENANT", items: [], nextCursor: null }
      if (path === endpoints.timeline(ROOM))
        return { mySide: "TENANT", asOf: null, items: [] }
      if (path === endpoints.notifications) return []
      if (path === endpoints.invitations) return []
      throw new Error(`모르는 주소: ${path}`)
    }) as HttpRequest
    return { calls, request }
  }
  const change = (request: RecordChange["request"]): RecordChange => ({
    request,
    role: "임차인",
    text: "사진 · 시험",
    update: () => {},
    options: { roomId: ROOM },
  })
  const roomGets = (calls: { method: string; path: string }[]) =>
    calls.filter((c) => c.method === "GET" && c.path === endpoints.room(ROOM))
      .length

  test("서버 사진 ID를 받기 전 자리표 주소로는 보내지 않아요", async () => {
    const { calls, request } = fakeServer()
    const records = createHttpRecords(request)
    await records.load(s)
    await expect(
      records.send(
        s,
        change(
          post(endpoints.photoAction(photoIdOf("c1", "b:0"), "hide-on-link")),
        ),
      ),
    ).rejects.toMatchObject({ code: "PHOTO_NOT_LOADED" })
    expect(calls.some((c) => c.method === "POST")).toBe(false)
  })

  test("서버 사진 ID면 보내고 호실을 다시 받아요", async () => {
    const { calls, request } = fakeServer()
    const records = createHttpRecords(request)
    await records.load(s)
    const before = roomGets(calls)
    await records.send(
      s,
      change(post(endpoints.photoAction("p-1", "mark-wrong"))),
    )
    expect(calls.filter((c) => c.method === "POST")).toEqual([
      { method: "POST", path: "/api/photos/p-1/mark-wrong" },
    ])
    expect(roomGets(calls)).toBe(before + 1)
  })

  test("지우기도 서버 사진 ID로 보내고 호실을 다시 받아요(흔적은 다시 받은 상세로 그려요)", async () => {
    const { calls, request } = fakeServer()
    const records = createHttpRecords(request)
    await records.load(s)
    const before = roomGets(calls)
    await records.send(s, change(post(endpoints.photoAction("p-1", "erase"))))
    expect(calls.filter((c) => c.method === "POST")).toEqual([
      { method: "POST", path: "/api/photos/p-1/erase" },
    ])
    expect(roomGets(calls)).toBe(before + 1)
  })

  test("가린 사본 업로드에 성공한 뒤에만 업로드 표와 함께 원본 지우기를 보낸다", async () => {
    const request = vi.fn(fakeServer().request)
    const upload = vi
      .fn()
      .mockRejectedValueOnce(new Error("올리기 실패"))
      .mockResolvedValueOnce(["ticket"])
    const records = createHttpRecords(request, { upload })
    await records.load(s)
    const action = change(erasePhotoRequest("p-1", "redacted-data"))
    await expect(records.send(s, action)).rejects.toThrow("올리기 실패")
    expect(request.mock.calls.some(([method]) => method === "POST")).toBe(false)

    await records.send(s, action)
    expect(upload).toHaveBeenLastCalledWith(ROOM, ["redacted-data"])
    expect(request).toHaveBeenCalledWith(
      "POST",
      endpoints.photoAction("p-1", "erase"),
      {
        body: { redactedUpload: "ticket" },
      },
    )
  })

  test("그사이 지운 사진이라 거절되면(ALREADY_ERASED) 호실을 다시 받아 지금 상태로 그려요", async () => {
    const { calls, request } = fakeServer(
      new ApiError({ status: 409, code: "ALREADY_ERASED" }),
    )
    const records = createHttpRecords(request)
    await records.load(s)
    const before = roomGets(calls)
    await expect(
      records.send(
        s,
        change([
          post(endpoints.photoAction("p-1", "mark-wrong")),
          post(endpoints.photoAction("p-2", "mark-wrong")),
        ]),
      ),
    ).rejects.toMatchObject({ code: "ALREADY_ERASED" })
    expect(roomGets(calls)).toBe(before + 1)
  })
})

describe("지운 사진의 흔적 문구는 회원 화면·링크 화면·내려받기가 같이 써요(03 불변식 16)", () => {
  test("본인이 지운 사진은 측·시각, 다른 사람의 요청은 측 없이, 사유도 측도 모르면 시각만", () => {
    expect(
      erasedPhotoText({ side: "LANDLORD", reason: "PRIVACY" }, "12월 1일"),
    ).toBe("개인정보 때문에 지운 사진 · 집주인 · 12월 1일")
    expect(
      erasedPhotoText({ side: "TENANT", reason: "THIRD_PARTY" }, "12월 1일"),
    ).toBe("다른 사람의 요청으로 지운 사진 · 12월 1일")
    // 내려받기 기록.json은 측·시각만 줘요. 측이 있으면 올린 사람이 지운 것(ERASE_PHOTO)
    expect(erasedPhotoText({ side: "TENANT" }, "12월 1일")).toBe(
      "개인정보 때문에 지운 사진 · 세입자 · 12월 1일",
    )
    expect(erasedPhotoText({ side: null }, "12월 1일")).toBe(
      "지운 사진 · 12월 1일",
    )
  })
})

// 정산 완료·합류 전 기록에서도 개인정보 사진 지우기는 돼요(06 PHO-5c, #779). 다른 사진 행동은 그리지 않아요
describe("읽기 전용 기록의 내 사진 관리는 지우기만 보여요", () => {
  const show = (photos: ServerPhotoCard[], hidden = false) => {
    const onAction = vi.fn<(request: RecordRequest) => void>()
    const { repair } = repairFromDetail(body(photos), new Map())
    render(
      <PhotoVisibility
        r={{ ...repair, hidden }}
        role="임차인"
        onAction={onAction}
        readOnly
      />,
    )
    fireEvent.click(screen.getByText("내 사진 관리"))
    return onAction
  }

  test("서버가 erase를 준 내 사진만 나오고, [지우기]로 서버 사진 ID를 보내요", () => {
    const onAction = show(
      [
        card({
          id: "p-1",
          hiddenOnLink: true,
          availableActions: ["show-on-link", "mark-wrong", "erase"],
        }),
        card({ id: "p-2", sortOrder: 1, availableActions: ["mark-wrong"] }),
      ],
      true,
    )
    // 다른 사진 행동과 예전 전체 숨김 해제는 그리지 않아요
    expect(screen.queryByRole("button", { name: "다시 공개" })).toBeNull()
    expect(
      screen.queryByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeNull()
    expect(screen.queryByRole("button", { name: "전체 숨김 해제" })).toBeNull()
    expect(
      screen.getAllByRole("checkbox", { name: /수리 전 \d 선택/ }),
    ).toHaveLength(1)
    fireEvent.click(screen.getByRole("checkbox", { name: "전체 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    fireEvent.click(
      within(screen.getByRole("dialog")).getByRole("button", {
        name: "지우기",
      }),
    )
    expect(onAction.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-1", "erase")),
    ])
  })

  test("erase를 준 내 사진이 있을 때만 사진 관리를 열어요", () => {
    const of = (photos: ServerPhotoCard[]) =>
      hasErasablePhoto(repairFromDetail(body(photos), new Map()).repair)
    expect(of([card({ id: "p-1", availableActions: ["erase"] })])).toBe(true)
    expect(of([card({ id: "p-1", availableActions: ["mark-wrong"] })])).toBe(
      false,
    )
    // 상대가 올린 사진은 서버가 erase를 주지 않지만, 줘도 내 사진이 아니면 열지 않아요
    expect(
      of([
        card({
          id: "p-1",
          uploadedBy: "LANDLORD",
          availableActions: ["erase"],
        }),
      ]),
    ).toBe(false)
  })
})

// 수리 상세 페이지: 정산 완료·합류 전 기록(readOnly)이면 [내 사진 관리]를 지우기 모드로 열어요(06 PHO-5c, #779).
// accountId를 넘기지 않아 서버를 부르지 않고 넘긴 수리 건(서버 사진 카드를 옮긴 값)을 그대로 그려요
describe("수리 상세 페이지는 읽기 전용 기록에서 사진 관리를 지우기 모드로 열어요", () => {
  const page = (
    photos: ServerPhotoCard[],
    o: { readOnly: boolean; isGuest?: boolean },
  ) => {
    const onAction = vi.fn<(request: RecordRequest) => void>()
    const { repair } = repairFromDetail(body(photos), new Map())
    const db = createDemo()
    const room = { ...db.rooms[0], id: repair.roomId, status: "정산 완료" }
    render(
      <ApiProvider api={fakeApi()} accountId="dev-tenant">
        <RepairDetailPage
          r={repair}
          onNotify={() => {}}
          room={room as (typeof db.rooms)[0]}
          role="임차인"
          db={db}
          isGuest={o.isGuest}
          readOnly={o.readOnly}
          onBack={() => {}}
          onAction={onAction}
          onOpenModal={() => {}}
          onRecur={() => {}}
          onOpenRepair={() => {}}
          onCopyShareLink={() => {}}
          canAddRepair={false}
          partPhotos={[]}
          inspections={[]}
          renderPartPhoto={() => null}
          itemMasks={() => []}
          onPrefillUsed={() => {}}
        />
      </ApiProvider>,
    )
    return onAction
  }
  const photoManagement = () =>
    screen.queryByRole("button", { name: "사진 관리" })

  test("erase를 받은 내 사진이 있으면 지우기만 보이고, 서버 사진 ID로 지워요", () => {
    const onAction = page(
      [
        card({
          id: "p-1",
          hiddenOnLink: true,
          availableActions: ["show-on-link", "mark-wrong", "erase"],
        }),
        card({ id: "p-2", sortOrder: 1, availableActions: ["mark-wrong"] }),
      ],
      { readOnly: true },
    )
    fireEvent.click(photoManagement()!)
    expect(screen.queryByRole("button", { name: "다시 공개" })).toBeNull()
    expect(
      screen.queryByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeNull()
    expect(
      screen.getByRole("checkbox", { name: "수리 전 1 선택" }),
    ).toBeTruthy()
    expect(
      screen.queryByRole("checkbox", { name: "수리 전 2 선택" }),
    ).toBeNull()
    fireEvent.click(screen.getByRole("checkbox", { name: "수리 전 1 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    fireEvent.click(
      within(screen.getByRole("dialog")).getByRole("button", {
        name: "지우기",
      }),
    )
    expect(onAction.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("p-1", "erase")),
    ])
  })

  test("erase를 받은 내 사진이 없으면 사진 관리 메뉴를 두지 않아요", () => {
    page([card({ id: "p-1", availableActions: ["mark-wrong"] })], {
      readOnly: true,
    })
    expect(photoManagement()).toBeNull()
  })

  test("링크로 본 사람(손님)에게는 지우기 모드를 열지 않아요", () => {
    page([card({ id: "p-1", availableActions: ["erase"] })], {
      readOnly: true,
      isGuest: true,
    })
    expect(photoManagement()).toBeNull()
  })
})

// F-12: "돈·정산 기록은 계속할 수 있어요"는 거주 종료(정산 전)에만 보이고, 정산 완료 뒤에는 읽기·내려받기만이라고 보여요(08 465)
describe("수리 상세의 거주 종료·정산 완료 안내", () => {
  const show = (status: "거주 중" | "거주 종료" | "정산 완료") => {
    const { repair } = repairFromDetail(body([]), new Map())
    const db = createDemo()
    const room = { ...db.rooms[0], id: repair.roomId, status }
    render(
      <ApiProvider api={fakeApi()} accountId="dev-tenant">
        <RepairDetailPage
          r={repair}
          onNotify={() => {}}
          room={room as (typeof db.rooms)[0]}
          role="임차인"
          db={db}
          readOnly={status === "정산 완료"}
          onBack={() => {}}
          onAction={vi.fn()}
          onOpenModal={() => {}}
          onRecur={() => {}}
          onOpenRepair={() => {}}
          onCopyShareLink={() => {}}
          canAddRepair={false}
          partPhotos={[]}
          inspections={[]}
          renderPartPhoto={() => null}
          itemMasks={() => []}
          onPrefillUsed={() => {}}
        />
      </ApiProvider>,
    )
  }
  const keepGoing = () => screen.queryByText(/돈·정산 기록은 계속할 수 있어요/)
  const readOnly = () =>
    screen.queryByText("정산이 끝나 이 기록은 읽기와 내려받기만 돼요.")

  test("거주 종료면 돈·정산 기록을 이어 갈 수 있다고 보여요", () => {
    show("거주 종료")
    expect(keepGoing()).toBeTruthy()
    expect(readOnly()).toBeNull()
  })

  test("정산 완료면 이어 갈 수 있다는 말 대신 읽기·내려받기만이라고 보여요", () => {
    show("정산 완료")
    expect(keepGoing()).toBeNull()
    expect(readOnly()).toBeTruthy()
  })

  test("거주 중이면 둘 다 없어요", () => {
    show("거주 중")
    expect(keepGoing()).toBeNull()
    expect(readOnly()).toBeNull()
  })
})

// F-7: 수리비 제안 시각은 UTC 원문이 아니라 한국 날짜이고, 합의된 안(서버가 회차를 주지 않음)은 회차를 지어내지 않아요
describe("수리비 제안 표시(F-7)", () => {
  test("한국 자정을 넘긴 UTC 제안 시각은 한국 날짜로, 합의된 안에는 회차가 없어요", () => {
    const { repair } = repairFromDetail(
      {
        ...body([]),
        money: {
          status: "AGREED",
          availableActions: [],
          agreed: {
            proposalId: "p2",
            proposedBySide: "TENANT",
            proposedAt: "2026-12-02T17:46:03.932167Z",
            lines: [{ kind: "LANDLORD", amount: 50000 }],
          },
        },
      } as RepairCaseDetailBody,
      new Map(),
    )
    expect(repair.proposal?.at).toBe("2026.12.03")
    expect(repair.proposal?.round).toBeUndefined()
  })
})

// 서버가 준 사진 추가(photos)를 화면이 버리지 않아요. 빠져 있어 서버 호실에서 [수리 후 사진 추가]가 보이지 않았어요(REP-7g)
describe("수리 건 사진 추가 버튼", () => {
  const detail = (status: RepairCaseDetailBody["status"], actions: string[]) =>
    repairFromDetail(
      { ...body([card({ id: "p-1" })]), status, availableActions: actions },
      new Map(),
    )
  test("서버가 준 photos는 화면 행동에 남는다", () => {
    expect(detail("IN_PROGRESS", ["photos"]).availableActions).toContain(
      "photos",
    )
    expect(detail("IN_PROGRESS", []).availableActions).not.toContain("photos")
  })
  const render_ = (
    status: RepairCaseDetailBody["status"],
    actions: string[],
  ) => {
    const onOpenModal = vi.fn()
    const served = {
      ...body([card({ id: "p-1" })]),
      status,
      availableActions: actions,
    }
    // 상세는 서버 응답(GET /api/repair-cases/{id})으로 그려요. SCREEN_ACTIONS 거르기까지 실제 경로로 지나가요
    const api = fakeApi((method, path) =>
      method === "GET" && path === endpoints.repairCase("c1")
        ? served
        : undefined,
    )
    const { repair } = repairFromDetail(served, new Map())
    const db = createDemo()
    const room = { ...db.rooms[0], id: repair.roomId }
    render(
      <ApiProvider api={api} accountId="dev-tenant">
        <RepairDetailPage
          r={repair}
          onNotify={() => {}}
          room={room as (typeof db.rooms)[0]}
          role="임차인"
          db={db}
          onBack={() => {}}
          onAction={() => {}}
          onOpenModal={onOpenModal}
          accountId="dev-tenant"
          onRecur={() => {}}
          onOpenRepair={() => {}}
          onCopyShareLink={() => {}}
          canAddRepair={false}
          partPhotos={[]}
          inspections={[]}
          renderPartPhoto={() => null}
          itemMasks={() => []}
          onPrefillUsed={() => {}}
        />
      </ApiProvider>,
    )
    return onOpenModal
  }
  test("처리 중이고 서버가 photos를 주면 [수리 후 사진 추가]가 수리 후 사진 창을 연다", async () => {
    const onOpenModal = render_("IN_PROGRESS", ["photos"])
    fireEvent.click(
      await screen.findByRole("button", { name: /수리 후 사진 추가/ }),
    )
    expect(onOpenModal).toHaveBeenCalledWith("after")
  })
  // #909 리뷰: [사진 추가] 창도 다른 사진 칸(PhotoField)처럼 올리기 영역을 쓰고, 빈 채로 보내지 않아요
  test("시작 전 [사진 추가] 창은 공통 사진 칸이고, 사진 없이 누르면 보내지 않고 안내해요", async () => {
    const calls: string[] = []
    const served = {
      ...body([card({ id: "p-1" })]),
      availableActions: ["photos"],
    }
    const api = fakeApi((method, path) => {
      calls.push(`${method} ${path}`)
      return method === "GET" && path === endpoints.repairCase("c1")
        ? served
        : undefined
    })
    const { repair } = repairFromDetail(served, new Map())
    const db = createDemo()
    const room = { ...db.rooms[0], id: repair.roomId }
    render(
      <ApiProvider api={api} accountId="dev-tenant">
        <RepairDetailPage
          r={repair}
          onNotify={() => {}}
          room={room as (typeof db.rooms)[0]}
          role="임차인"
          db={db}
          onBack={() => {}}
          onAction={() => {}}
          onOpenModal={() => {}}
          accountId="dev-tenant"
          onRecur={() => {}}
          onOpenRepair={() => {}}
          onCopyShareLink={() => {}}
          canAddRepair={false}
          partPhotos={[]}
          inspections={[]}
          renderPartPhoto={() => null}
          itemMasks={() => []}
          onPrefillUsed={() => {}}
        />
      </ApiProvider>,
    )
    fireEvent.click(await screen.findByRole("button", { name: /^사진 추가$/ }))
    const dialog = await screen.findByRole("dialog", { name: "사진 추가" })
    expect(
      within(dialog).getByText("사진을 선택하거나 촬영해 주세요"),
    ).toBeTruthy()
    expect(within(dialog).getByText("필수 · 1~10장")).toBeTruthy()
    fireEvent.click(within(dialog).getByRole("button", { name: "사진 추가" }))
    expect(
      await within(dialog).findByText("사진을 1장 이상 첨부해 주세요."),
    ).toBeTruthy()
    // 사진 보기 주소(POST /api/photos/view-urls)는 따로라, 사진 추가 주소로 간 요청만 봐요
    expect(calls).not.toContain("POST /api/repair-cases/c1/photos")
  })
  test("서버가 photos를 주지 않으면 사진 추가 버튼이 없다", async () => {
    render_("IN_PROGRESS", [])
    await screen.findByText("수전에서 물이 새요")
    expect(screen.queryByRole("button", { name: /사진 추가/ })).toBeNull()
  })
})

// 같은 곳 재발(REP-5d, #918): 서버가 주는 recur 버튼과 이전 건 연결을 화면이 버리지 않아요
describe("수리 건 재발 연결", () => {
  test("서버가 준 recur는 화면 행동에 남고, previousCaseId는 이전 건 연결이 된다", () => {
    const done = repairFromDetail(
      {
        ...body([card({ id: "p-1" })]),
        status: "DONE",
        closedBy: "BOTH",
        availableActions: ["recur"],
      },
      new Map(),
    )
    expect(done.availableActions).toContain("recur")
    expect(done.repair.recurrenceOf).toBeUndefined()

    const again = repairFromDetail(
      { ...body([card({ id: "p-1" })]), previousCaseId: "c0" },
      new Map(),
    )
    expect(again.repair.recurrenceOf).toBe("c0")
  })
})
