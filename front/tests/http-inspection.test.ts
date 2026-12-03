import { fakeServer as mockServer } from "./support/fake-server"
import { expect, test, vi } from "vitest"
import type { PhotoUploadsApi } from "../src/api/photo-uploads"
import { createHttpRecords } from "../src/api/http-records"
import {
  getInspection,
  inspectionFromDetail,
  inspectionPhotoIdsOf,
  moveInInspectionId,
  type InspectionDetailBody,
  type InspectionItemBody,
} from "../src/api/http-inspection-view"
import { thumbUrls } from "../src/api/http-photo-view"
import { httpAvailableActions } from "../src/api/http-available-actions"
import { isConnected } from "../src/api/connected"
import { ApiError } from "../src/api/errors"
import type { HttpRequest } from "../src/api/http-client"
import { endpoints } from "../src/api/endpoints"
import {
  inspectionIdIn,
  inspectionIdOf,
  post,
  postWithPhotos,
  type RecordChange,
} from "../src/api/records"
import {
  addedItemAnswerText,
  addsMissingDefect,
  confirmAll,
  confirmableItems,
  confirmAllButtons,
  confirmReach,
  counterpartItemsAwaitingAnswer,
  inspectionStatus,
  lockedAlone,
  lockedAloneAwaiting,
  lockedText,
  lockedWithNoDefects,
  inspectionSteps,
  lockAloneDialogText,
  lockAloneText,
  requestConfirmText,
} from "../src/lib/inspection-rules"
import {
  emptyState,
  type PartyStatus,
  type Room,
  type RoomServerState,
} from "../src/data/demo"

// 입주 점검 API 연결(06 4-7, #357): 서버 점검 → 화면 모델, 점검 ID 찾기, 요청 주소·모양
const s = { accountId: "dev-tenant" }
const ROOM = "302"
const INSPECTION = "0193a000-0000-7000-8000-000000000001"

const item = (over: Partial<InspectionItemBody> = {}): InspectionItemBody => ({
  id: "item-1",
  status: "PENDING",
  addedBy: "LANDLORD",
  addedAfterLock: false,
  addedAfterEnd: false,
  createdAt: "2026-11-20T01:00:00Z",
  version: {
    no: 2,
    roomPartId: "part-1",
    partName: "욕실 타일",
    description: "금이 가 있어요",
  },
  photos: [],
  nextRerequestAt: null,
  availableActions: ["respond"],
  ...over,
})
const inspection = (
  over: Partial<InspectionDetailBody> = {},
): InspectionDetailBody => ({
  id: INSPECTION,
  roomRecordId: ROOM,
  kind: "MOVE_IN",
  status: "REQUESTED",
  mySide: "TENANT",
  authorSide: "LANDLORD",
  late: false,
  lockedAt: null,
  lockReason: null,
  createdAt: "2026-11-20T00:00:00Z",
  asOf: null,
  items: [item()],
  counterpartCanRequestAt: "2026-11-27T00:00:00Z",
  availableActions: ["items", "confirm-all"],
  ...over,
})
const timeline = (...items: unknown[]) => ({
  mySide: "TENANT",
  asOf: null,
  items,
})
const started = (kind: "MOVE_IN" | "MOVE_OUT", id = INSPECTION) => ({
  id: `a-${kind}`,
  at: "2026-11-20T00:00:00Z",
  type: "START_INSPECTION",
  side: "LANDLORD",
  target: { kind: "INSPECTION", id },
  reason: null,
  payload: { kind },
  photos: [],
})
const roomDetail = (availableActions: string[]) => ({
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
  availableActions,
})

// 호실 하나 + 경과 + 점검 상세를 주는 가짜 서버. POST는 적어 두고, fail이면 그 오류로 거절해요
function fakeServer(opts: {
  started?: boolean
  // 퇴거 점검도 시작했으면 그 상세(#660)
  moveOut?: InspectionDetailBody
  roomActions?: string[]
  detail?: InspectionDetailBody
  fail?: ApiError
}) {
  const calls: { method: string; path: string; body?: unknown }[] = []
  const request = (async (
    method: string,
    path: string,
    o?: { body?: unknown },
  ) => {
    calls.push({ method, path, body: o?.body })
    if (method === "POST") {
      if (opts.fail) throw opts.fail
      return undefined
    }
    if (path.startsWith(`${endpoints.rooms}?`))
      return {
        items: [{ ...roomDetail([]), nextStep: "NONE" }],
        nextCursor: null,
      }
    if (path === endpoints.room(ROOM))
      return roomDetail(opts.roomActions ?? ["repair-cases"])
    if (path.startsWith(endpoints.repairCases(ROOM)))
      return { asOf: null, mySide: "TENANT", items: [], nextCursor: null }
    if (path === endpoints.timeline(ROOM))
      return timeline(
        ...(opts.started ? [started("MOVE_IN")] : []),
        ...(opts.moveOut ? [started("MOVE_OUT", opts.moveOut.id)] : []),
      )
    if (path === endpoints.inspection(INSPECTION))
      return opts.detail ?? inspection()
    if (opts.moveOut && path === endpoints.inspection(opts.moveOut.id))
      return opts.moveOut
    if (path === endpoints.notifications) return []
    if (path === endpoints.invitations) return []
    throw new Error(`모르는 주소: ${path}`)
  }) as HttpRequest
  return { calls, request }
}
const change = (request: RecordChange["request"]): RecordChange => ({
  request,
  role: "임차인",
  text: "점검 · 시험",
  update: () => {},
  options: { roomId: ROOM },
})
const roomOf = (records: ReturnType<typeof createHttpRecords>) =>
  records.getSnapshot().rooms.find((r) => r.id === ROOM) as Room

test("서버 점검을 화면 모델로 바꾼다: 상태·작성 측·항목 판 번호·응답·버튼", () => {
  const { session, items } = inspectionFromDetail(
    inspection({
      items: [
        item(),
        item({
          id: "item-2",
          status: "NEED_MORE",
          addedBy: "TENANT",
          nextRerequestAt: "2026-11-30T00:00:00Z",
          availableActions: ["supplement", "corrections"],
        }),
      ],
    }),
  )

  expect(session).toMatchObject({
    author: "임대인",
    status: "확인 요청",
    noDefects: false,
    server: { id: INSPECTION, availableActions: ["items", "confirm-all"] },
  })
  expect(items[0]).toMatchObject({
    id: "item-1",
    roomId: ROOM,
    kind: "in",
    // 서버 항목에는 제목이 없어 부위 이름을 써요
    title: "욕실 타일",
    description: "금이 가 있어요",
    ack: "확인 대기",
    author: "임대인",
    publication: "requested",
    version: 2,
    roomPartId: "part-1",
    server: { availableActions: ["respond"], addedAfterLock: false },
  })
  // 화면에 버튼이 없는 행동 이름은 빼요
  expect(items[1].server?.availableActions).toEqual(["supplement"])
  expect(items[1].ack).toBe("보충 요청")
  // 다음 보충 가능 시각 7일 전 = 마지막 보충 시각(lib/reask.ts가 세는 기준)
  expect(items[1].reaskedAt).toBe("2026-11-23T00:00:00.000Z")
})

test("작성 중에는 기준 측 항목만 초안이고, 상대가 더한 항목은 기준 측에게 보여 바로 답한다(#286)", () => {
  // 상대(세입자)가 보는 작성 중 점검: 자기가 더한 항목만 와요
  const counterpart = inspectionFromDetail(
    inspection({
      status: "DRAFT",
      items: [item({ id: "mine", addedBy: "TENANT", availableActions: [] })],
      availableActions: ["items"],
    }),
  )
  // 기준 측(집주인)이 보는 같은 점검: 자기 항목은 초안, 상대 항목은 보이는 기록
  const author = inspectionFromDetail(
    inspection({
      status: "DRAFT",
      mySide: "LANDLORD",
      items: [
        item({ id: "base", addedBy: "LANDLORD", availableActions: [] }),
        item({
          id: "theirs",
          addedBy: "TENANT",
          availableActions: ["respond"],
        }),
      ],
      availableActions: ["items", "request-confirm"],
    }),
  )

  expect(counterpart.session.status).toBe("작성 중")
  expect(counterpart.items.map((i) => [i.id, i.publication])).toEqual([
    ["mine", "requested"],
  ])
  expect(author.items.map((i) => [i.id, i.publication])).toEqual([
    ["base", "draft"],
    ["theirs", "requested"],
  ])
  expect(confirmableItems(author.items, "임대인").map((i) => i.id)).toEqual([
    "theirs",
  ])
})

test("하자 기록 없음: 확인 요청 뒤 기준 측 항목이 없을 때만(누가 봐도 같다)", () => {
  // 상대가 더한 항목만 있음: 확인하는 쪽에도 기준 측에도 하자 기록 없음
  const onlyCounterpart = inspectionFromDetail(
    inspection({ items: [item({ addedBy: "TENANT" })] }),
  )
  // 기준 측이 자기 항목이 있는 점검을 봄: 하자 기록 없음이 아니에요(#357 리뷰)
  const authorView = inspectionFromDetail(
    inspection({ mySide: "LANDLORD", items: [item({ addedBy: "LANDLORD" })] }),
  )
  const draft = inspectionFromDetail(inspection({ status: "DRAFT", items: [] }))

  expect(onlyCounterpart.session.noDefects).toBe(true)
  expect(authorView.session.noDefects).toBe(false)
  expect(draft.session.noDefects).toBe(false)
})

test("잠긴 점검의 하자 기록 없음 표시는 서버 lockReason이 NO_ITEMS일 때만이다(#417 리뷰)", () => {
  // 기준 측 항목 없이 상대가 더한 항목만 있어 잠긴 점검(ALL_RESOLVED, #409): 하자 카드가 있어 하자 기록 없음이 아니에요
  const counterpartOnly = inspectionFromDetail(
    inspection({
      status: "LOCKED",
      lockedAt: "2026-11-21T00:00:00Z",
      lockReason: "ALL_RESOLVED",
      items: [item({ addedBy: "TENANT", status: "ACK" })],
    }),
  )
  const empty = inspectionFromDetail(
    inspection({
      status: "LOCKED",
      lockedAt: "2026-11-21T00:00:00Z",
      lockReason: "NO_ITEMS",
      items: [],
    }),
  )

  expect(counterpartOnly.session.noDefects).toBe(true)
  expect(lockedWithNoDefects(counterpartOnly.session)).toBe(false)
  expect(lockedWithNoDefects(empty.session)).toBe(true)
})

test("혼자 잠근 점검(SOLO)은 단독 기록 · 상대 확인 없음으로 보이고, 답이 없던 항목은 확인 없음이다(08 9장, #465 리뷰)", () => {
  // 집주인이 상대 없이 [혼자 잠그기]: 항목 상태는 서버가 그대로 둬요(#392)
  const solo = inspectionFromDetail(
    inspection({
      mySide: "LANDLORD",
      status: "LOCKED",
      lockedAt: "2026-11-21T00:00:00Z",
      lockReason: "SOLO",
      items: [item({ status: "PENDING", availableActions: [] })],
    }),
  )
  const answered = inspectionFromDetail(
    inspection({
      mySide: "LANDLORD",
      status: "LOCKED",
      lockedAt: "2026-11-21T00:00:00Z",
      lockReason: "ALL_RESOLVED",
      items: [item({ status: "ACK", availableActions: [] })],
    }),
  )

  expect(lockedAlone(solo.session)).toBe(true)
  expect(lockedText(solo.session)).toBe(
    "점검 완료 · 잠김 · 단독 기록(상대 확인 없음)",
  )
  expect(lockedAloneAwaiting(solo.session, solo.items[0])).toBe(true)
  // 상대가 답해 잠긴 점검과 같은 말이 아니에요
  expect(lockedAlone(answered.session)).toBe(false)
  expect(lockedText(answered.session)).toBe("점검 완료 · 잠김")
  expect(lockedAloneAwaiting(answered.session, answered.items[0])).toBe(false)
  // 항목이 없어도 SOLO면 하자 기록 없음이 아니라 단독 기록이에요(06 INSP-1g)
  const soloEmpty = inspectionFromDetail(
    inspection({ status: "LOCKED", lockReason: "SOLO", items: [] }),
  )
  expect(lockedWithNoDefects(soloEmpty.session)).toBe(false)
  expect(lockedText(soloEmpty.session)).toBe(
    "점검 완료 · 잠김 · 단독 기록(상대 확인 없음)",
  )
  // 나중에 연결된 상대(세입자)가 봐도 머리는 같고, 집주인이 쓴 항목에 답할 쪽은 세입자예요(보는 사람과 상관없음)
  const lateViewer = inspectionFromDetail(
    inspection({
      mySide: "TENANT",
      status: "LOCKED",
      lockReason: "SOLO",
      items: [item({ addedBy: "LANDLORD", status: "PENDING" })],
    }),
  )
  expect(lockedText(lateViewer.session)).toBe(
    "점검 완료 · 잠김 · 단독 기록(상대 확인 없음)",
  )
  expect(lockedAloneAwaiting(lateViewer.session, lateViewer.items[0])).toBe(
    true,
  )
  expect(lateViewer.items[0].author).toBe("임대인")
  // 보류·이견은 이미 답이 붙어 확인 없음으로 바꾸지 않아요
  const disputed = inspectionFromDetail(
    inspection({
      status: "LOCKED",
      lockReason: "SOLO",
      items: [item({ status: "DISPUTE" })],
    }),
  )
  expect(lockedAloneAwaiting(disputed.session, disputed.items[0])).toBe(false)
})

test("목업에서 혼자 마친 점검(soloLocked)도 단독 기록으로 보인다", () => {
  const mock = {
    author: "임대인",
    status: "잠김",
    startedAt: "2026-11-20",
    noDefects: true,
    soloLocked: true,
  } as const
  expect(lockedAlone(mock)).toBe(true)
  expect(lockedText(mock)).toBe("점검 완료 · 잠김 · 단독 기록(상대 확인 없음)")
  expect(lockedText({ ...mock, soloLocked: false })).toBe(
    "점검 완료 · 잠김 · 하자 기록 없음",
  )
})

test("상대가 더한 항목에 답이 남았을 때만 잠금 두 조건을 함께 안내한다(03 H, #409)", () => {
  const waiting = inspectionFromDetail(
    inspection({ items: [item({ addedBy: "TENANT", status: "PENDING" })] }),
  )
  const answered = inspectionFromDetail(
    inspection({ items: [item({ addedBy: "TENANT", status: "NEED_MORE" })] }),
  )
  const empty = inspectionFromDetail(inspection({ items: [] }))
  const withAuthorItems = inspectionFromDetail(
    inspection({
      items: [
        item({ id: "base", addedBy: "LANDLORD" }),
        item({ id: "theirs", addedBy: "TENANT" }),
      ],
    }),
  )

  expect(counterpartItemsAwaitingAnswer(waiting.session, waiting.items)).toBe(
    true,
  )
  expect(counterpartItemsAwaitingAnswer(answered.session, answered.items)).toBe(
    false,
  )
  expect(counterpartItemsAwaitingAnswer(empty.session, empty.items)).toBe(false)
  // 기준 측 항목이 있으면 하자 기록 없음 점검이 아니라 평소 안내예요
  expect(
    counterpartItemsAwaitingAnswer(
      withAuthorItems.session,
      withAuthorItems.items,
    ),
  ).toBe(false)
})

test("남은 항목 모두 확인 대상은 서버의 미응답(확인 기다림·상대 미확인) 중 응답 버튼이 있는 항목이다", () => {
  const { items } = inspectionFromDetail(
    inspection({
      items: [
        item({ id: "pending" }),
        item({ id: "unconfirmed", status: "UNCONFIRMED" }),
        item({ id: "answered", status: "NEED_MORE" }),
        item({ id: "no-button", availableActions: [] }),
      ],
    }),
  )
  const ids = confirmableItems(items, "임차인").map((i) => i.id)

  expect(ids).toEqual(["pending", "unconfirmed"])
  // 확인 창이 미리 돌려 보는 규칙도 같은 대상을 받아요
  const db = { ...emptyState(), inspections: structuredClone(items) }
  expect(() =>
    confirmAll(db, "임차인", ids, { pending: 2, unconfirmed: 2 }),
  ).not.toThrow()
})

test("잠금은 서버 상태 그대로다: 모든 항목에 답이 붙어도 화면이 잠그지 않는다(#326)", () => {
  const answered = inspectionFromDetail(
    inspection({ items: [item({ status: "ACK" })] }),
  )
  const locked = inspectionFromDetail(
    inspection({
      status: "LOCKED",
      lockedAt: "2026-11-25T00:00:00Z",
      lockReason: "ALL_RESOLVED",
    }),
  )
  const room = (session: typeof answered.session) =>
    ({ moveIn: session }) as Room

  expect(inspectionStatus(room(answered.session), answered.items, "in")).toBe(
    "확인 요청",
  )
  expect(inspectionStatus(room(locked.session), locked.items, "in")).toBe(
    "잠김",
  )
  expect(locked.session.server).toMatchObject({
    lockedAt: "2026-11-25T00:00:00Z",
    lockReason: "ALL_RESOLVED",
  })
})

test("경과의 입주 점검 시작 줄에서 점검 ID를 찾는다(퇴거 점검은 건너뜀)", () => {
  expect(
    moveInInspectionId(
      timeline(started("MOVE_OUT", "out-id"), started("MOVE_IN")),
    ),
  ).toBe(INSPECTION)
  expect(moveInInspectionId(timeline(started("MOVE_OUT", "out-id")))).toBe(null)
})

test("호실을 받을 때 입주 점검도 받고, 버튼은 서버가 준 것만 꺼낸다", async () => {
  const { request } = fakeServer({ started: true })
  const records = createHttpRecords(request)

  await records.load(s)

  const room = roomOf(records)
  expect(room.moveIn?.server?.id).toBe(INSPECTION)
  expect(records.getSnapshot().inspections.map((i) => i.id)).toEqual(["item-1"])
  const db = records.getSnapshot()
  expect(httpAvailableActions.inspection(db, room, "in", "임차인")).toEqual([
    "items",
    "confirm-all",
  ])
  expect(
    httpAvailableActions.inspectionItem(db.inspections[0], "임차인"),
  ).toEqual(["respond"])
  // 링크로 보는 중 등은 버튼이 없어요
  expect(
    httpAvailableActions.inspection(db, room, "in", "임차인", {
      readOnly: true,
    }),
  ).toEqual([])
  // 퇴거 점검은 아직 연결 전이에요
  expect(httpAvailableActions.inspection(db, room, "out", "임차인")).toEqual([])
})

test("점검이 없으면 호실 상세의 inspections가 시작 버튼이다(입주 점검 시작만, 06 4-3)", async () => {
  const shown = createHttpRecords(
    fakeServer({ roomActions: ["repair-cases", "inspections"] }).request,
  )
  const hidden = createHttpRecords(
    fakeServer({ roomActions: ["repair-cases"] }).request,
  )
  await shown.load(s)
  await hidden.load(s)

  expect(
    httpAvailableActions.inspection(
      shown.getSnapshot(),
      roomOf(shown),
      "in",
      "임차인",
    ),
  ).toEqual(["start"])
  expect(
    httpAvailableActions.inspection(
      hidden.getSnapshot(),
      roomOf(hidden),
      "in",
      "임차인",
    ),
  ).toEqual([])
})

test("퇴거 점검도 경과에서 찾아 받고, 버튼은 서버가 준 것만 꺼낸다(#660)", async () => {
  const { calls, request } = fakeServer({
    started: true,
    moveOut: inspection({
      id: "out-id",
      kind: "MOVE_OUT",
      status: "DRAFT",
      items: [item({ id: "out-item", addedBy: "TENANT" })],
      availableActions: ["items", "request-confirm", "finish"],
    }),
  })
  const records = createHttpRecords(request)
  await records.load(s)

  const room = roomOf(records)
  expect(room.moveIn?.server?.id).toBe(INSPECTION)
  expect(room.moveOut?.server?.id).toBe("out-id")
  const db = records.getSnapshot()
  expect(db.inspections.map((i) => [i.id, i.kind])).toEqual([
    ["item-1", "in"],
    ["out-item", "out"],
  ])
  expect(httpAvailableActions.inspection(db, room, "out", "임차인")).toEqual([
    "items",
    "request-confirm",
    "finish",
  ])
  // 점검 마침은 서버 퇴거 점검 ID로 보내요
  await records.send(
    s,
    change(
      post(endpoints.inspectionAction(inspectionIdIn(room, "out"), "finish")),
    ),
  )
  expect(calls.filter((c) => c.method === "POST")).toEqual([
    { method: "POST", path: "/api/inspections/out-id/finish", body: undefined },
  ])
})

test("퇴거 점검의 나란히 보기는 부위 묶음과 표시를 기록 ID로 꺼내고, 입주 점검에는 없다(INSP-3b, #660)", () => {
  const out = inspectionFromDetail(
    inspection({
      id: "out-id",
      kind: "MOVE_OUT",
      sideBySide: {
        parts: [
          {
            roomPartId: "wall",
            partName: "욕실 벽",
            mark: "PREEXISTING",
            moveInItems: [{ id: "in-item" }],
            repairCases: [{ id: "repair-1" }],
            moveOutItemIds: ["out-item"],
          },
          {
            roomPartId: "door",
            partName: "현관문",
            mark: null,
            moveInItems: [],
            repairCases: [],
            moveOutItemIds: ["out-item-2"],
          },
        ],
      },
    }),
  )
  expect(out.session.server?.sideBySide).toEqual([
    {
      roomPartId: "wall",
      partName: "욕실 벽",
      mark: "PREEXISTING",
      moveInItemIds: ["in-item"],
      repairCaseIds: ["repair-1"],
      moveOutItemIds: ["out-item"],
    },
    {
      roomPartId: "door",
      partName: "현관문",
      mark: null,
      moveInItemIds: [],
      repairCaseIds: [],
      moveOutItemIds: ["out-item-2"],
    },
  ])
  const moveIn = inspectionFromDetail(inspection({ sideBySide: null }))
  expect(moveIn.session.server?.sideBySide).toBeUndefined()
})

test("퇴거 점검이 없으면 호실 상세의 move-out-inspections가 시작 버튼이다(06 4-3, #660)", async () => {
  const shown = createHttpRecords(
    fakeServer({ roomActions: ["inspections", "move-out-inspections"] })
      .request,
  )
  const hidden = createHttpRecords(
    fakeServer({ roomActions: ["inspections"] }).request,
  )
  await shown.load(s)
  await hidden.load(s)

  expect(
    httpAvailableActions.inspection(
      shown.getSnapshot(),
      roomOf(shown),
      "out",
      "임차인",
    ),
  ).toEqual(["start"])
  expect(
    httpAvailableActions.inspection(
      hidden.getSnapshot(),
      roomOf(hidden),
      "out",
      "임차인",
    ),
  ).toEqual([])
})

test("서버에서 받은 점검은 서버 점검 ID로 주소를 만든다", async () => {
  const { calls, request } = fakeServer({ started: true })
  const records = createHttpRecords(request)
  await records.load(s)

  const id = inspectionIdIn(roomOf(records), "in")
  expect(id).toBe(INSPECTION)
  await records.send(
    s,
    change(
      post(endpoints.inspectionAction(id, "confirm-all"), {
        items: [{ id: "item-1", seenVersionNo: 2 }],
      }),
    ),
  )

  expect(calls.filter((c) => c.method === "POST")).toEqual([
    {
      method: "POST",
      path: `/api/inspections/${INSPECTION}/confirm-all`,
      body: { items: [{ id: "item-1", seenVersionNo: 2 }] },
    },
  ])
})

test("점검을 아직 받지 못했으면 자리표 주소로 보내지 않는다", async () => {
  const { calls, request } = fakeServer({})
  const records = createHttpRecords(request)
  await records.load(s)

  await expect(
    records.send(
      s,
      change(
        post(
          endpoints.inspectionAction(
            inspectionIdOf(ROOM, "in"),
            "request-confirm",
          ),
        ),
      ),
    ),
  ).rejects.toMatchObject({ code: "INSPECTION_NOT_LOADED" })
  // 퇴거 점검도 같아요(#660)
  await expect(
    records.send(
      s,
      change(
        post(
          endpoints.inspectionAction(
            inspectionIdOf(ROOM, "out"),
            "request-confirm",
          ),
        ),
      ),
    ),
  ).rejects.toMatchObject({ code: "INSPECTION_NOT_LOADED" })
  expect(calls.some((c) => c.method === "POST")).toBe(false)
})

test("상대가 먼저 시작했으면(INSPECTION_EXISTS) 그 점검을 다시 받아 열고 안내한다", async () => {
  const exists = new ApiError({
    status: 409,
    code: "INSPECTION_EXISTS",
    detail: "이미 시작된 점검(정산)이 있어요. 그쪽으로 열게요",
  })
  const opts = { fail: exists, started: false }
  const records = createHttpRecords(fakeServer(opts).request)
  await records.load(s)
  expect(roomOf(records).moveIn).toBeUndefined()

  // 화면을 연 사이 상대가 먼저 시작했어요
  opts.started = true
  await expect(
    records.send(
      s,
      change(post(endpoints.inspections(ROOM), { kind: "MOVE_IN" })),
    ),
  ).rejects.toBe(exists)
  expect(roomOf(records).moveIn?.server?.id).toBe(INSPECTION)
})

test("항목 더하기는 사진을 먼저 올리고 받은 업로드 표를 본문에 넣는다(06 4-7)", async () => {
  const { calls, request } = fakeServer({ started: true })
  const uploads: { roomId: string; photos: readonly string[] }[] = []
  const photoUploads: PhotoUploadsApi = {
    upload: async (roomId, photos) => {
      uploads.push({ roomId, photos })
      return photos.map((_, i) => `ticket-${i}`)
    },
  }
  const records = createHttpRecords(request, photoUploads)
  await records.load(s)

  await records.send(
    s,
    change(
      postWithPhotos(
        endpoints.inspectionAction(
          inspectionIdIn(roomOf(records), "in"),
          "items",
        ),
        { roomPartId: "part-1", description: "타일이 깨졌어요" },
        ["data:image/jpeg;base64,AA", "data:image/jpeg;base64,BB"],
      ),
    ),
  )

  expect(uploads).toEqual([
    {
      roomId: ROOM,
      photos: ["data:image/jpeg;base64,AA", "data:image/jpeg;base64,BB"],
    },
  ])
  expect(calls.filter((c) => c.method === "POST")).toEqual([
    {
      method: "POST",
      path: `/api/inspections/${INSPECTION}/items`,
      body: {
        roomPartId: "part-1",
        description: "타일이 깨졌어요",
        uploadTickets: ["ticket-0", "ticket-1"],
      },
    },
  ])
})

test("사진이 없으면 빈 업로드 표를 보내고, 부위 사진도 사진을 먼저 올린다(#857)", async () => {
  const { calls, request } = fakeServer({ started: true })
  const upload = vi.fn(async (_roomId: string, photos: readonly string[]) =>
    photos.map(() => "ticket"),
  )
  const records = createHttpRecords(request, { upload })
  await records.load(s)
  const id = inspectionIdIn(roomOf(records), "in")

  await records.send(
    s,
    change(
      postWithPhotos(
        endpoints.inspectionAction(id, "items"),
        { roomPartId: "part-1", description: "금이 가 있어요" },
        [],
      ),
    ),
  )
  expect(calls.filter((c) => c.method === "POST").at(-1)?.body).toEqual({
    roomPartId: "part-1",
    description: "금이 가 있어요",
    uploadTickets: [],
  })

  // 부위 사진도 항목처럼 업로드 표로 보내요(06 4-7 part-photos)
  upload.mockClear()
  await records.send(
    s,
    change(
      postWithPhotos(
        endpoints.inspectionAction(id, "part-photos"),
        { roomPartId: "part-1" },
        ["data:image/jpeg;base64,AA"],
      ),
    ),
  )
  expect(upload).toHaveBeenCalledTimes(1)
  expect(calls.filter((c) => c.method === "POST").at(-1)).toEqual({
    method: "POST",
    path: `/api/inspections/${INSPECTION}/part-photos`,
    body: { roomPartId: "part-1", uploadTickets: ["ticket"] },
  })
})

test("더한 하자에 답할 상대는 서버와 같은 기준이다: 연결됨·초대됨만, 공유 중단·상대 없음·거절·탈퇴는 없음(06 4-7)", () => {
  const withStatus = (
    counterpartStatus: PartyStatus,
    myStatus: PartyStatus = "CONNECTED",
  ) =>
    ({
      server: { counterpartStatus, myStatus } as RoomServerState,
    }) as Room
  expect(confirmReach(withStatus("CONNECTED"))).toBe("connected")
  expect(confirmReach(withStatus("INVITED"))).toBe("invited")
  for (const s of [
    "EMPTY",
    "NUMBER_ONLY",
    "REJECTED",
    "WITHDRAWN",
    "SHARING_STOPPED",
  ] as const)
    expect(confirmReach(withStatus(s))).toBe("none")
  // 내가 공유를 그만뒀어도 확인 요청은 열리지 않아요
  expect(confirmReach(withStatus("CONNECTED", "SHARING_STOPPED"))).toBe("none")

  // 받을 상대가 없으면 "상대가 답해요"라고 쓰지 않아요(03 1-4 ⑦)
  expect(addedItemAnswerText("connected")).toMatch(/상대가 맞아요·보류·이견/)
  // 초대된 상대는 연결 전에도 링크로 보고, 답은 연결한 뒤에 해요
  expect(addedItemAnswerText("invited")).toMatch(
    /연결 전에도 기록 링크로 볼 수 있고/,
  )
  expect(addedItemAnswerText("invited")).toMatch(/연결한 뒤에/)
  expect(addedItemAnswerText("none")).not.toMatch(/답해요/)
  // 지금 더하는 하자만 말하고, 앞서 보낸 확인 요청은 단정하지 않아요
  expect(addedItemAnswerText("none")).toMatch(
    /지금 더하는 하자에는 확인 요청이 가지 않아요/,
  )
  expect(addedItemAnswerText("none")).not.toMatch(/않았어요/)
})

test("작성 중 기준 측만 기록 창을 쓰고, 작성 중 상대·확인 요청 뒤 양쪽은 빠뜨린 하자 창을 연다(INSP-1d)", () => {
  // 서버가 items를 주면 누구든 더해요
  expect(addsMissingDefect("작성 중", true)).toBe(false)
  expect(addsMissingDefect("작성 중", false)).toBe(true)
  expect(addsMissingDefect("확인 요청", true)).toBe(true)
  expect(addsMissingDefect("확인 요청", false)).toBe(true)
})

test("작성 중 상대에게도 서버가 준 items 버튼이 그대로 보인다", () => {
  const { session } = inspectionFromDetail(
    inspection({
      status: "DRAFT",
      items: [],
      availableActions: ["items"],
    }),
  )
  const room = { moveIn: session } as Room
  expect(
    httpAvailableActions.inspection(emptyState(), room, "in", "임차인"),
  ).toEqual(["items"])
})

test("연결한 점검 API만 서버로 보낸다(부위 사진 포함, #857)", () => {
  expect(isConnected("GET", endpoints.timeline(ROOM))).toBe(true)
  expect(isConnected("GET", endpoints.inspection(INSPECTION))).toBe(true)
  expect(isConnected("POST", endpoints.inspections(ROOM))).toBe(true)
  for (const a of [
    "items",
    "part-photos",
    "request-confirm",
    "confirm-all",
    "lock-alone",
    "finish",
  ] as const)
    expect(isConnected("POST", endpoints.inspectionAction(INSPECTION, a))).toBe(
      true,
    )
  for (const a of ["respond", "supplement"] as const)
    expect(isConnected("POST", endpoints.inspectionItemAction("i", a))).toBe(
      true,
    )
})

test("서버 부위 사진 묶음을 화면의 부위 사진으로 바꾸고, 사진 주소도 함께 받는다(06 4-7 partPhotos, #857)", () => {
  const card = (id: string, sortOrder: number) =>
    ({
      id,
      uploadedBy: "TENANT",
      sortOrder,
      hiddenOnLink: false,
      markedWrongAt: null,
      erased: null,
      availableActions: [],
    }) as unknown as InspectionItemBody["photos"][number]
  const body = inspection({
    items: [],
    partPhotos: [
      {
        roomPartId: "part-1",
        partName: "거실 바닥",
        addedBy: "LANDLORD",
        createdAt: "2026-03-02T01:00:00Z",
        description: null,
        photos: [card("p2", 1), card("p1", 0)],
      },
    ],
  })
  expect(inspectionPhotoIdsOf(body)).toEqual(["p2", "p1"])
  const { partPhotos } = inspectionFromDetail(
    body,
    new Map([
      ["p1", "https://img/p1"],
      ["p2", "https://img/p2"],
    ]),
  )
  expect(partPhotos).toHaveLength(1)
  expect(partPhotos[0]).toMatchObject({
    roomId: body.roomRecordId,
    kind: "in",
    roomPartId: "part-1",
    zone: "거실 바닥",
    title: "거실 바닥 부위 사진",
    description: "",
    author: "임대인",
    photos: ["https://img/p1", "https://img/p2"],
  })
})

test("모두 확인 자리의 버튼은 기준 측과 상대 측에 맞게 나온다(#417 리뷰)", () => {
  // 기준 측(임대인) 항목 없이 상대(임차인)가 더한 항목만 있는 점검
  const counterpartOnly = inspectionFromDetail(
    inspection({ items: [item({ addedBy: "TENANT" })] }),
  )
  const withAuthorItems = inspectionFromDetail(inspection())
  const mine = (s: typeof counterpartOnly.session, role: string) =>
    s.author === role

  // 기준 측: 상대가 더한 항목에 답하는 "남은 항목 모두 확인"만(하자 기록 없음 확인은 NOT_COUNTERPART_SIDE)
  expect(
    confirmAllButtons(
      counterpartOnly.session,
      mine(counterpartOnly.session, "임대인"),
      true,
    ),
  ).toEqual({ noDefects: false, items: true })
  // 상대 측: "하자 기록 없음 확인"만(자기가 더한 항목에는 답하지 않음)
  expect(
    confirmAllButtons(
      counterpartOnly.session,
      mine(counterpartOnly.session, "임차인"),
      true,
    ),
  ).toEqual({ noDefects: true, items: false })
  // 기준 측 항목이 있으면 상대 측은 평소처럼 "남은 항목 모두 확인"
  expect(
    confirmAllButtons(
      withAuthorItems.session,
      mine(withAuthorItems.session, "임차인"),
      true,
    ),
  ).toEqual({ noDefects: false, items: true })
  // 서버가 confirm-all을 주지 않으면 아무 버튼도 없음(이미 확인함·답할 항목 없음)
  expect(
    confirmAllButtons(
      counterpartOnly.session,
      mine(counterpartOnly.session, "임차인"),
      false,
    ),
  ).toEqual({ noDefects: false, items: false })
})

test("혼자 잠그기: 서버가 준 lock-alone만 버튼이 되고, 본문 없이 점검 주소로 보낸다(06 4-7, #504)", async () => {
  const detail = inspection({
    mySide: "TENANT",
    authorSide: "TENANT",
    items: [item({ addedBy: "TENANT", availableActions: [] })],
    availableActions: ["items", "lock-alone"],
  })
  expect(inspectionFromDetail(detail).session.server?.availableActions).toEqual(
    ["items", "lock-alone"],
  )
  const { calls, request } = fakeServer({ started: true, detail })
  const records = createHttpRecords(request)
  await records.load(s)
  await records.send(
    s,
    change(
      post(
        endpoints.inspectionAction(
          inspectionIdIn(roomOf(records), "in"),
          "lock-alone",
        ),
      ),
    ),
  )
  expect(calls.filter((c) => c.method === "POST")).toEqual([
    {
      method: "POST",
      path: `/api/inspections/${INSPECTION}/lock-alone`,
      body: undefined,
    },
  ])
})

test("점검 마침: 서버가 준 finish만 버튼 목록에 남는다(06 4-7, INSP-3)", () => {
  const detail = inspection({
    mySide: "TENANT",
    authorSide: "TENANT",
    availableActions: ["items", "finish", "unknown-action"],
  })
  expect(inspectionFromDetail(detail).session.server?.availableActions).toEqual(
    ["items", "finish"],
  )
})

test("혼자 잠그기가 SOLO_NOT_ALLOWED로 거절되면 점검을 다시 받아 지금 버튼으로 그린다(#504)", async () => {
  const opts: Parameters<typeof fakeServer>[0] = {
    started: true,
    detail: inspection({
      mySide: "TENANT",
      authorSide: "TENANT",
      availableActions: ["items", "lock-alone"],
    }),
    fail: new ApiError({
      status: 409,
      code: "SOLO_NOT_ALLOWED",
      detail: "아직 상대의 답을 기다리는 중이에요",
    }),
  }
  const records = createHttpRecords(fakeServer(opts).request)
  await records.load(s)
  expect(roomOf(records).moveIn?.server?.availableActions).toContain(
    "lock-alone",
  )

  // 그사이 상대가 연결돼 서버가 더는 lock-alone을 주지 않아요
  opts.detail = inspection({
    mySide: "TENANT",
    authorSide: "TENANT",
    availableActions: ["items"],
  })
  await expect(
    records.send(
      s,
      change(post(endpoints.inspectionAction(INSPECTION, "lock-alone"))),
    ),
  ).rejects.toMatchObject({ code: "SOLO_NOT_ALLOWED" })
  expect(roomOf(records).moveIn?.server?.availableActions).not.toContain(
    "lock-alone",
  )
})

test("점검 사진은 실제 썸네일과 지운 흔적을 표시하고 서버가 허용한 사진만 관리한다", async () => {
  const photo = {
    id: "photo-live",
    stage: "EVIDENCE",
    uploadedBy: "LANDLORD" as const,
    sortOrder: 1,
    createdAt: "2026-11-20T01:00:00Z",
    markedWrongAt: null,
    hiddenOnLink: true,
    erased: null,
    availableActions: ["show-on-link", "mark-wrong", "erase"],
  }
  const server = mockServer((method, path) => {
    if (method === "GET" && path === endpoints.inspection(INSPECTION))
      return inspection({
        items: [
          item({
            photos: [
              {
                ...photo,
                id: "photo-raced",
                sortOrder: 2,
                markedWrongAt: photo.createdAt,
              },
              {
                ...photo,
                id: "photo-erased",
                sortOrder: 3,
                erased: {
                  side: "LANDLORD",
                  at: photo.createdAt,
                  reason: "ERASE_PHOTO",
                },
              },
              photo,
            ],
          }),
        ],
      })
    if (method === "POST" && path === endpoints.photoViewUrls)
      return {
        items: [
          { photoId: "photo-live", url: "https://photo.example.test/thumb" },
          {
            photoId: "photo-raced",
            url: null,
            erased: {
              side: "LANDLORD",
              at: photo.createdAt,
              reason: "ERASE_PHOTO",
            },
          },
        ],
      }
  })

  const detail = await getInspection(server.request, INSPECTION)
  const {
    items: [record],
  } = inspectionFromDetail(
    detail,
    await thumbUrls(server.request, inspectionPhotoIdsOf(detail)),
  )
  expect(server.calls[1].body).toEqual({
    photoIds: ["photo-raced", "photo-live"],
    variant: "THUMB",
  })
  expect(record.photos[0]).toEqual("https://photo.example.test/thumb")
  expect(decodeURIComponent(record.photos[1])).toContain(
    "개인정보 때문에 지운 사진",
  )
  expect(record.photos[2]).toEqual(record.photos[1])
  expect(record.wrongPhotos).toBeUndefined()
  expect(record.hiddenPhotos).toEqual(["0"])
  expect(record.serverPhotos).toEqual({
    "0": {
      id: "photo-live",
      mine: false,
      availableActions: ["show-on-link", "mark-wrong", "erase"],
    },
  })
})

test("퇴거 점검 시작 시각은 UTC 원문이 아니라 한국 날짜로 보인다(F-10)", () => {
  // 한국 자정을 넘긴 시각: UTC로는 전날이에요
  const out = inspectionFromDetail(
    inspection({ kind: "MOVE_OUT", createdAt: "2026-12-02T18:33:46.579892Z" }),
  )
  // 같은 줄의 입주일(moveInDate)과 같은 모양
  expect(out.session.startedAt).toBe("2026-12-03")
})

// UX-1: 받을 상대가 없는 호실에서 [점검 확인 요청]이 상대에게 간다고 약속하지 않아요
test("점검 확인 요청 안내는 받을 상대 상태대로 사실만 말해요", () => {
  expect(requestConfirmText("connected")).toMatch(/^상대에게 확인 요청이 가요/)
  expect(requestConfirmText("invited")).toMatch(
    /연결 전에도 기록 링크로 볼 수 있고/,
  )
  expect(requestConfirmText("invited")).not.toMatch(/요청이 가요/)
  const none = requestConfirmText("none")
  expect(none).toMatch(/요청이 상대에게 가지 않아요/)
  expect(none).toMatch(/혼자 점검 잠그기/)
  expect(none).not.toMatch(/상대가 (항목마다|확인하면)/)
  expect(lockAloneText("none")).toMatch(/확인 요청이 가지 않았어요/)
  expect(lockAloneText("connected")).toBe(
    "기다리지 않고 잠글 수 있어요. 남은 항목은 확인 없음으로 남아요.",
  )
  expect(lockAloneText("invited")).toBe(lockAloneText("connected"))
})

test("받을 상대가 없으면 혼자 잠그기 창·진행 막대도 상대를 기다리지 않아요", () => {
  expect(lockAloneDialogText("none")).not.toMatch(/상대가 답하지/)
  expect(lockAloneDialogText("connected")).toMatch(/상대가 답하지 않은 항목/)
  expect(inspectionSteps("none")).toHaveLength(4)
  expect(inspectionSteps("none")[2]).toBe("혼자 잠그기")
  expect(inspectionSteps("invited")).toEqual(inspectionSteps("connected"))
  expect(inspectionSteps("connected")[2]).toBe("확인 · 이견 정리")
})
