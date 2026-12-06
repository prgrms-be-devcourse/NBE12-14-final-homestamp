import type { RoomPartList } from "@/lib/room-parts"
import { isConnected, notConnected } from "./connected"
import {
  emptyState,
  type DemoState,
  type Event,
  type Inspection,
  type PartPhoto,
  type Notice,
  type Repair,
  type Room,
  type SettlementServerState,
} from "@/data/demo"
import { listAllRepairs, type RepairList } from "./http-repair-cases"
import {
  getInspection,
  inspectionFromDetail,
  inspectionIdInTimeline,
  inspectionPhotoIdsOf,
} from "./http-inspection-view"
import { thumbUrls } from "./http-photo-view"
import {
  getRoomSettlement,
  isSettlementBody,
  settlementFromDetail,
  type SettlementDetailBody,
} from "./http-settlement-view"
import { endpoints } from "./endpoints"
import { toNotices } from "./http-notifications"
import { ApiError } from "./errors"
import type { HttpRequest } from "./http-client"
import { createHttpPhotoUploads, type PhotoUploadsApi } from "./photo-uploads"
import {
  eventsFromTimeline,
  getTimeline,
  type RoomTimelineBody,
} from "./http-timeline"
import {
  getRoomDetail,
  isNotFound,
  listAllRooms,
  roomFromDetail,
  roomFromSummary,
} from "./http-rooms"
import { listInvitations, roomFromInvitation } from "./http-invitations"
import {
  inspectionIdOf,
  isMissing,
  isNone,
  settlementIdOf,
  type RecordsApi,
} from "./records"
import type { Session } from "./types"

// 점검을 아직 받지 못해 서버 점검 ID를 모를 때(받기가 실패했거나 받는 중)
const inspectionNotLoaded = () =>
  new ApiError({
    status: 0,
    code: "INSPECTION_NOT_LOADED",
    detail: "점검을 불러오지 못했어요. 잠시 뒤 다시 시도해 주세요.",
  })
// 정산을 아직 받지 못해 서버 정산 ID를 모를 때(#442)
const settlementNotLoaded = () =>
  new ApiError({
    status: 0,
    code: "SETTLEMENT_NOT_LOADED",
    detail: "정산을 불러오지 못했어요. 잠시 뒤 다시 시도해 주세요.",
  })
// 수리 건 상세를 아직 받지 못해 서버 사진 ID를 모를 때(#543). 자리표 photoIdOf는 "기록 ID:b:0"이라 ':'가 들어 있고,
// 서버 사진 ID(UUID)에는 ':'가 없어요
const photoNotLoaded = () =>
  new ApiError({
    status: 0,
    code: "PHOTO_NOT_LOADED",
    detail: "사진을 불러오지 못했어요. 잠시 뒤 다시 시도해 주세요.",
  })
const isPhotoPlaceholder = (path: string) =>
  /^\/api\/photos\/[^/]*%3A[^/]*\//i.test(path)
const isPhotoAction = (path: string) => path.startsWith("/api/photos/")

// HTTP 기록 API: 서버에서 받은 기록을 화면 모델로 바꿔 두고, 기록을 바꾸는 요청은 POST로 보낸 뒤 다시 받아요.
// 호실은 http-rooms가 서버 모양(06 4-3)을 화면 모델로 바꿔요. 나머지는 연결할 때 변환 함수를 서버 모양에 맞춰 바꿔요.
// 아직 연결 전인 목록은 빈 목록으로 두고, 다른 목록(호실)은 그대로 받아요
// 수리 건은 서버 목록과 같은 순서(등록 시각 새것부터, 같으면 ID, 06 4-6)로 둬요
// proposalIdOf가 만든 자리표 안 ID(`{기록 ID}:{current|change|exclude}-proposal`)가 든 돈 안건 주소
const PROPOSAL_PLACEHOLDER =
  /^\/api\/proposals\/[^/]*%3A(current|change|exclude)-proposal\//
const atMs = (r: Repair) => (r.createdAt ? Date.parse(r.createdAt) || 0 : 0)
const newestFirst = (a: Repair, b: Repair) =>
  atMs(b) - atMs(a) || (a.id < b.id ? 1 : a.id > b.id ? -1 : 0)

// photoUploads: 사진을 함께 보내는 요청(ApiRequest.photos)의 사진을 올려 업로드 표로 바꿔요(06 4-5)
export function createHttpRecords(
  request: HttpRequest,
  photoUploads: PhotoUploadsApi = createHttpPhotoUploads(request),
): RecordsApi {
  let state: DemoState = emptyState()
  const listeners = new Set<() => void>()
  const emit = () => listeners.forEach((l) => l())
  // 받기를 시작한 차례. 호실마다 마지막으로 반영한 받기의 시작 차례를 freshAt에 둬요.
  // 늦게 끝난 받기(load·loadRoom)가 더 늦게 시작한 받기의 값을 덮지 않게 해요
  let tick = 0
  const freshAt = new Map<string, number>()
  const newer = (roomId: string, startedAt: number) =>
    (freshAt.get(roomId) ?? 0) > startedAt
  // 받은 초대 목록도 마지막으로 반영한 받기의 시작 차례를 둬요. 먼저 시작한 전체 받기(load)가 늦게 끝나도
  // 연결·거절 뒤 새로 받은 목록에서 빠진 초대가 다시 나타나지 않게 해요(#431 리뷰)
  let invitationsAt = 0
  // 지금 기록의 계정. api는 앱에서 한 번만 만들어 로그아웃 뒤에도 남아요(App.tsx).
  // 다른 계정으로 받기 시작하면 앞 계정의 기록을 모두 비워요. 경과·수리 건은 측마다 보이는 범위가 달라(03 3-1)
  // "앞서 받은 값 두기"가 앞 계정의 값을 보이면 안 돼요(#368 리뷰)
  let owner: string | undefined
  const forAccount = (s: Session) => {
    if (owner === s.accountId) return
    const had = owner !== undefined
    owner = s.accountId
    state = emptyState()
    freshAt.clear()
    invitationsAt = 0
    settlements.clear()
    settlementAt.clear()
    if (had) emit()
  }
  // 기다리는 사이 계정이 바뀌었으면 그 받기의 값은 버려요
  const stale = (s: Session) => owner !== s.accountId
  // 호실 상세와 수리 건 목록(GET /api/rooms/{id}/repair-cases, 06 4-6)을 따로 받아요(한쪽 실패가 다른 쪽을 버리지 않게).
  // - 상세가 404(남의 호실·없는 호실)면 호실을 빼요(ROOM-2a). 수리 건 목록만 404여도 호실은 빼지 않아요
  // - 상세가 다른 오류(500·연결 끊김)면 목록 값은 두고 오류를 함께 돌려줘요. 부른 쪽이 화면에 알려요(버튼이 조용히 사라지지 않게)
  // - 수리 건 목록만 실패하면 그 호실의 수리 건은 앞서 받은 것을 둬요(list 없음). 알리지 않아요(다음 받기 때 다시 받아요)
  // 목록에 아직 없는 호실(before 없음)은 상세만으로 만들어요.
  // 경과(GET /api/rooms/{id}/timeline, REP-11)도 함께 받아요. 경과만 실패하면 수리 건 목록처럼 앞서 받은 경과를 둬요(#359)
  // 입주·퇴거 점검은 그 경과의 점검 시작 줄에서 ID를 찾아 상세(GET /api/inspections/{id})를 받아요(#357·#660).
  // 경과나 점검 상세 하나라도 실패하면 두 점검 모두 앞서 받은 것을 둬요(inspections 없음, 항목이 점검 머리와 어긋나지 않게).
  // 점검이 없으면 빈 목록이에요
  type Detail = {
    room: Room | null
    list?: RepairList
    timeline?: RoomTimelineBody
    inspections?: Inspection[]
    // 점검 상세의 부위 사진(06 4-7 partPhotos). inspections와 늘 함께 받아요
    partPhotos?: PartPhoto[]
    error?: unknown
  }
  const kept = (roomId: string) => {
    const r = state.rooms.find((r) => r.id === roomId)
    return { moveIn: r?.moveIn, moveOut: r?.moveOut }
  }
  // 호실의 정산(GET /api/rooms/{id}/settlement, #442)은 퇴거·정산 화면에 들어갈 때(loadSettlement)와 그 호실에서 행동한 뒤에만
  // 받아요(#509). 홈·호실 받기(load·loadRoom)는 받지 않고, 받아 둔 정산을 호실에 다시 붙여요(withSettlement).
  // 호실보다 정산을 먼저 받아도(정산 화면으로 바로 들어옴) 잃지 않게 호실과 따로 둬요. 없으면 아직 받지 않은 정산(undefined)이에요
  const settlements = new Map<string, SettlementServerState | null>()
  // 호실마다 마지막으로 반영한 정산 받기의 시작 차례. 늦게 끝난 정산 받기가 더 늦게 시작한 받기의 값을 덮지 않게 해요
  const settlementAt = new Map<string, number>()
  const withSettlement = (r: Room): Room =>
    settlements.has(r.id) ? { ...r, settlement: settlements.get(r.id) } : r
  const inspectionOf = async (
    timeline: RoomTimelineBody,
    kind: "MOVE_IN" | "MOVE_OUT",
  ) => {
    const id = inspectionIdInTimeline(timeline, kind)
    if (!id)
      return {
        session: undefined,
        items: [] as Inspection[],
        partPhotos: [] as PartPhoto[],
      }
    const b = await getInspection(request, id)
    // 항목 사진 썸네일은 view-urls로 따로 받아요(수리 건 상세와 같음, #733). 401 말고는 사진만 "불러오지 못함"이에요
    return inspectionFromDetail(
      b,
      await thumbUrls(request, inspectionPhotoIdsOf(b)),
    )
  }
  // 두 점검을 함께 받아요. 하나라도 실패하면 undefined(앞서 받은 두 점검을 둠)
  const inspectionsOf = async (timeline: RoomTimelineBody | undefined) => {
    if (!timeline) return undefined
    try {
      const [moveIn, moveOut] = await Promise.all([
        inspectionOf(timeline, "MOVE_IN"),
        inspectionOf(timeline, "MOVE_OUT"),
      ])
      return {
        moveIn: moveIn.session,
        moveOut: moveOut.session,
        items: [...moveIn.items, ...moveOut.items],
        partPhotos: [...moveIn.partPhotos, ...moveOut.partPhotos],
      }
    } catch {
      return undefined
    }
  }
  const detailOf = async (
    s: Session,
    roomId: string,
    before?: Room,
  ): Promise<Detail> => {
    const [d, l, t] = await Promise.allSettled([
      getRoomDetail(request, roomId),
      // 부위 목록은 수리 건 줄의 구역을 찾는 데만 써요(호실마다 한 번, 줄마다 부르지 않음, #916)
      listAllRepairs(
        request,
        roomId,
        // 받지 못해도 목록은 그대로 받아요(구역 대신 서버의 부위 이름)
        request<RoomPartList | undefined>("GET", endpoints.roomParts(roomId))
          .then((b) => b?.parts)
          .catch(() => undefined),
      ),
      getTimeline(request, roomId),
    ])
    if (d.status === "rejected") {
      if (isNotFound(d.reason))
        return {
          room: null,
          list: { asOf: null, items: [] },
          inspections: [],
          partPhotos: [],
        }
      const room = before ? { ...before, ...kept(roomId) } : null
      return { room, error: d.reason }
    }
    // 줄 모양은 withEvents가 확인해요(다르면 그 호실은 앞서 받은 경과를 둬요)
    const timeline =
      t.status === "fulfilled" && t.value && typeof t.value === "object"
        ? t.value
        : undefined
    const fresh = await inspectionsOf(timeline)
    const room = roomFromDetail(d.value, s.accountId, before)
    return {
      room: {
        ...room,
        ...(fresh
          ? { moveIn: fresh.moveIn, moveOut: fresh.moveOut }
          : kept(roomId)),
      },
      list: l.status === "fulfilled" ? l.value : undefined,
      timeline,
      inspections: fresh?.items,
      partPhotos: fresh?.partPhotos,
    }
  }
  // 받은 호실의 점검 항목·부위 사진으로 바꿔요. 받지 못한 호실은 앞서 받은 것을 두고, 목록에서 빠진 호실 것은 지워요
  const withInspections = (
    rooms: readonly Room[],
    fresh: ReadonlyMap<string, Inspection[]>,
    freshPhotos: ReadonlyMap<string, PartPhoto[]>,
  ): Pick<DemoState, "inspections" | "partPhotos"> => {
    const roomIds = new Set(rooms.map((r) => r.id))
    return {
      inspections: [
        ...state.inspections.filter(
          (i) => roomIds.has(i.roomId) && !fresh.has(i.roomId),
        ),
        ...[...fresh.values()].flat(),
      ],
      partPhotos: [
        ...state.partPhotos.filter(
          (p) => roomIds.has(p.roomId) && !freshPhotos.has(p.roomId),
        ),
        ...[...freshPhotos.values()].flat(),
      ],
    }
  }
  // 받은 호실의 경과와 경과 기준 시각(asOf, 공유를 그만둔 뒤 "○월 ○일 기준")으로 바꿔요.
  // 받지 못했거나 모양이 다른 줄이 있는 호실은 앞서 받은 경과를 두고(호실·수리 건 반영은 막지 않아요), 목록에서 빠진 호실 것은 지워요.
  // 대상 이름(수리 건 제목)은 방금 받은 수리 건 목록에서 찾아요
  const withEvents = (
    rooms: readonly Room[],
    fresh: ReadonlyMap<string, RoomTimelineBody>,
    repairs: readonly Repair[],
  ): Pick<DemoState, "events" | "timelineAsOf"> => {
    const roomIds = new Set(rooms.map((r) => r.id))
    const converted = new Map<string, Event[]>()
    for (const [id, b] of fresh) {
      try {
        converted.set(id, eventsFromTimeline(id, b, repairs))
      } catch {
        // 앞서 받은 경과를 둬요(다음 받기 때 다시 받아요)
      }
    }
    const events = [
      ...state.events.filter(
        (e) => roomIds.has(e.roomId) && !converted.has(e.roomId),
      ),
      ...[...converted.values()].flat(),
    ]
    const timelineAsOf: Record<string, string | null> = {}
    for (const id of roomIds) {
      const asOf = converted.has(id)
        ? (fresh.get(id)!.asOf ?? null)
        : state.timelineAsOf?.[id]
      if (asOf !== undefined) timelineAsOf[id] = asOf
    }
    return { events, timelineAsOf }
  }
  // 받은 호실의 수리 건·목록 기준 시각으로 바꿔요. 받지 못한 호실은 앞서 받은 것을 두고, 목록에서 빠진 호실 것은 지워요
  const withRepairs = (
    rooms: readonly Room[],
    fresh: ReadonlyMap<string, RepairList>,
  ): Pick<DemoState, "repairs" | "repairListAsOf"> => {
    const roomIds = new Set(rooms.map((r) => r.id))
    const repairs = [
      ...state.repairs.filter(
        (r) => roomIds.has(r.roomId) && !fresh.has(r.roomId),
      ),
      ...[...fresh.values()].flatMap((l) => l.items),
    ].sort(newestFirst)
    const repairListAsOf: Record<string, string | null> = {}
    for (const id of roomIds) {
      const list = fresh.get(id)
      const asOf = list ? list.asOf : state.repairListAsOf?.[id]
      if (asOf !== undefined) repairListAsOf[id] = asOf
    }
    return { repairs, repairListAsOf }
  }
  // 정산 항목은 호실마다 받은 정산(room.settlement.items)에서 옮겨요. 정산을 받지 못한 호실은 앞서 받은 정산을 두므로 항목도 그 값이에요.
  // 부르기 전에 rooms에 withSettlement를 붙여 둬요
  const withSettlements = (
    rooms: readonly Room[],
  ): Pick<DemoState, "settlements"> => ({
    settlements: rooms.flatMap((r) => r.settlement?.items ?? []),
  })
  // 받은 초대(GET /api/invitations, ROOM-5). 실패해도 던지지 않고 오류를 돌려줘요(부른 쪽이 호실을 먼저 반영하게)
  const fetchInvitations = () =>
    listInvitations(request).then(
      (list) => ({ list: list.map(roomFromInvitation) }),
      (error: unknown) => ({ error }),
    )
  // 받은 초대만 다시 받아요. 끝난 초대에 답했을 때 목록에서 빼려고 써요(호실 상세·수리 건·경과는 다시 받지 않아요, #431 리뷰)
  const loadInvitations = async (s: Session) => {
    forAccount(s)
    const startedAt = ++tick
    const result = await fetchInvitations()
    if (stale(s) || startedAt <= invitationsAt) return
    if ("error" in result) throw result.error
    invitationsAt = startedAt
    state = { ...state, invitations: result.list }
    emit()
  }
  const load = async (s: Session) => {
    forAccount(s)
    const startedAt = ++tick
    // 06 4장의 목록 조회로 받을 수 있는 것: 내 호실, 알림.
    // 호실 화면 칸(입주일·만든 측·행동)은 상세에만 있어 호실마다 상세도 받아요.
    // 수리 건 목록·경과·입주 점검도 호실마다 상세와 함께 받아요(detailOf). 정산은 받지 않아요(퇴거·정산 화면에 들어갈 때 받아요, #509).
    // 받은 초대(GET /api/invitations, ROOM-5)도 함께 받아요. 초대만 실패하면 앞서 받은 초대를 두고 호실은 반영한 뒤 알려요
    const invited = fetchInvitations()
    const [summaries, notices, unreadNoticeCount] = await Promise.all([
      listAllRooms(request),
      request<unknown>("GET", endpoints.notifications)
        .then(toNotices)
        // 알림은 곁들이는 정보라 받지 못해도 호실·수리 건은 그대로 받아요. 연결 전이면 빈 목록, 그 밖의 오류면 앞서 받은 알림을 둬요
        .catch((e: unknown) =>
          e instanceof ApiError && e.code === "NOT_CONNECTED"
            ? ([] as Notice[])
            : state.notices,
        ),
      // 안 읽은 수는 서버 값을 써요(GET /api/me/notifications/unread-count). 받지 못하면 화면이 받은 목록에서 세요
      request<{ count: number }>("GET", endpoints.unreadCount)
        .then((b) => (typeof b?.count === "number" ? b.count : undefined))
        .catch(() => undefined),
    ])
    const invitations = await invited
    const before = new Map(state.rooms.map((r) => [r.id, r]))
    const listed = summaries.map((b) =>
      roomFromSummary(b, s.accountId, before.get(b.id)),
    )
    const results = await Promise.all(listed.map((r) => detailOf(s, r.id, r)))
    if (stale(s)) return
    const now = new Map(state.rooms.map((r) => [r.id, r]))
    // 기다리는 사이 더 늦게 시작한 받기(loadRoom)가 반영한 호실은 호실·수리 건 모두 그 값을 둬요
    const rooms = results
      .map(({ room }) =>
        room && newer(room.id, startedAt) ? (now.get(room.id) ?? null) : room,
      )
      .filter((r): r is Room => r !== null)
      .map(withSettlement)
    const fresh = new Map<string, RepairList>()
    const freshTimelines = new Map<string, RoomTimelineBody>()
    const freshInspections = new Map<string, Inspection[]>()
    const freshPartPhotos = new Map<string, PartPhoto[]>()
    for (const {
      room,
      list,
      timeline,
      inspections,
      partPhotos,
      error,
    } of results) {
      if (!room || error || newer(room.id, startedAt)) continue
      freshAt.set(room.id, startedAt)
      if (list) fresh.set(room.id, list)
      if (timeline) freshTimelines.set(room.id, timeline)
      if (inspections) freshInspections.set(room.id, inspections)
      if (partPhotos) freshPartPhotos.set(room.id, partPhotos)
    }
    const repaired = withRepairs(rooms, fresh)
    // 기다리는 사이 더 늦게 시작한 받기가 받은 초대를 반영했으면 그 값(과 이 받기의 초대 오류)은 버려요
    const invitationsFresh = startedAt > invitationsAt
    const takeInvitations = invitationsFresh && "list" in invitations
    if (takeInvitations) invitationsAt = startedAt
    state = {
      ...state,
      rooms,
      ...repaired,
      ...withEvents(rooms, freshTimelines, repaired.repairs),
      ...withInspections(rooms, freshInspections, freshPartPhotos),
      ...withSettlements(rooms),
      notices,
      unreadNoticeCount,
      invitations: takeInvitations ? invitations.list : state.invitations,
    }
    emit()
    const failed = results.find((r) => r.error)
    if (failed) throw failed.error
    if (invitationsFresh && "error" in invitations) throw invitations.error
  }
  // 목록에 없는 호실도 상세를 받아 넣어요. 만든 뒤 목록 다시 받기가 실패해도 새 호실 화면이 열려요(#241 리뷰).
  // 남의 호실·없는 호실(404)이면 넣지 않아 '찾을 수 없는 기록'이 그대로 보여요.
  const loadRoom = async (s: Session, roomId: string) => {
    forAccount(s)
    const startedAt = ++tick
    const {
      room: next,
      list,
      timeline,
      inspections,
      partPhotos,
      error,
    } = await detailOf(
      s,
      roomId,
      state.rooms.find((r) => r.id === roomId),
    )
    // 기다리는 사이 더 늦게 시작한 받기가 이미 반영했거나 계정이 바뀌었으면 이 값(오류 포함)은 버려요(#293·#368 리뷰)
    if (stale(s) || newer(roomId, startedAt)) return undefined
    if (error) throw error
    freshAt.set(roomId, startedAt)
    const known = state.rooms.some((r) => r.id === roomId)
    const mine = next && withSettlement(next)
    const rooms = !mine
      ? state.rooms.filter((r) => r.id !== roomId)
      : known
        ? state.rooms.map((r) => (r.id === roomId ? mine : r))
        : [mine, ...state.rooms]
    const fresh = new Map<string, RepairList>(list ? [[roomId, list]] : [])
    const repaired = withRepairs(rooms, fresh)
    const freshTimelines = new Map<string, RoomTimelineBody>(
      timeline ? [[roomId, timeline]] : [],
    )
    const freshInspections = new Map<string, Inspection[]>(
      inspections ? [[roomId, inspections]] : [],
    )
    const freshPartPhotos = new Map<string, PartPhoto[]>(
      partPhotos ? [[roomId, partPhotos]] : [],
    )
    state = {
      ...state,
      rooms,
      ...repaired,
      ...withEvents(rooms, freshTimelines, repaired.repairs),
      ...withInspections(rooms, freshInspections, freshPartPhotos),
      ...withSettlements(rooms),
    }
    emit()
    // 그린 값 기준: 경과는 줄 모양이 맞아 이번 것으로 바꿨을 때(withEvents가 앞선 경과를 두면 아님), 점검은 이번에 받은 점검이 있을 때
    let timelineTaken = false
    if (mine && timeline) {
      try {
        eventsFromTimeline(roomId, timeline, repaired.repairs)
        timelineTaken = true
      } catch {
        timelineTaken = false
      }
    }
    return {
      room: Boolean(mine),
      timeline: timelineTaken,
      inspections: Boolean(mine && inspections && inspections.length > 0),
    }
  }
  // 호실 하나의 정산만 받아요(#509). 퇴거·정산 화면에 들어갈 때와 그 호실에서 행동한 뒤에 불러요.
  // 404면 아직 열지 않은 정산(null)이고, 다른 오류거나 모양이 다르면 앞서 받은 정산을 둬요(던지지 않아요. 화면은 "불러오는 중"을 보이고
  // 다시 들어오면 다시 받아요)
  const loadSettlement = async (s: Session, roomId: string) => {
    forAccount(s)
    const startedAt = ++tick
    let next: SettlementServerState | null | undefined
    try {
      const body: SettlementDetailBody = await getRoomSettlement(
        request,
        roomId,
      )
      next = isSettlementBody(body) ? settlementFromDetail(body) : undefined
    } catch (e) {
      next = isNotFound(e) ? null : undefined
    }
    if (stale(s) || (settlementAt.get(roomId) ?? 0) > startedAt)
      return undefined
    if (next === undefined) return "failed" as const
    // 아직 열지 않은 정산(404)은 그릴 정산이 없어요
    settlementAt.set(roomId, startedAt)
    settlements.set(roomId, next)
    if (!state.rooms.some((r) => r.id === roomId)) return "failed" as const
    const rooms = state.rooms.map((r) =>
      r.id === roomId ? withSettlement(r) : r,
    )
    state = { ...state, rooms, ...withSettlements(rooms) }
    emit()
    return next === null ? ("none" as const) : ("loaded" as const)
  }
  // 정산을 바꾸는 행동(정산 열기·송금·송금 답·끝내기·정산 항목). 보증금·정산 항목의 안 답(/api/proposals)과 송금 고치기는
  // 주소로 알 수 없어, 그 호실의 정산을 받아 둔 적이 있으면(정산 화면에 들어갔음) 함께 다시 받아요
  const isSettlementPath = (roomId: string, path: string) =>
    path === endpoints.openSettlement(roomId) ||
    path.startsWith("/api/settlements/") ||
    path.startsWith("/api/settlement-items/") ||
    path.startsWith("/api/settlement-transfers/")
  // 점검 주소는 화면이 서버 점검 ID로 만들어요(inspectionIdIn, #357). 점검을 받기 전이라 목업 자리표(inspectionIdOf)가 든
  // 주소가 연결된 API로 가려 하면 보내지 않아요(없는 점검으로 404가 나지 않게). 연결 전 API는 http-client가 안내해요
  // 입주·퇴거 점검 모두 같아요(#660)
  const placeholderError = (roomId: string, path: string) => {
    const has = (kind: "in" | "out") =>
      path.startsWith(
        `/api/inspections/${encodeURIComponent(inspectionIdOf(roomId, kind))}/`,
      )
    if ((has("in") || has("out")) && isConnected("POST", path))
      return inspectionNotLoaded()
    // 정산도 같아요: 받기 전 자리표(호실 ID)로 연결된 정산 행동을 보내지 않아요(#442)
    const settlementPlaceholder = `/api/settlements/${encodeURIComponent(settlementIdOf(roomId))}/`
    if (path.startsWith(settlementPlaceholder) && isConnected("POST", path))
      return settlementNotLoaded()
    // 사진도 같아요: 서버 사진 ID를 받기 전 자리표로 연결된 사진 행동을 보내지 않아요(#543)
    if (isPhotoPlaceholder(path) && isConnected("POST", path))
      return photoNotLoaded()
    // 돈 안건의 안 ID를 화면이 모르면 자리표(proposalIdOf)로 보내지 않아요.
    // 수리 건 부담(http-repair-view moneyServer)·정산 보증금·항목(http-settlement-view)의 안은 서버 ID로 보내요
    if (PROPOSAL_PLACEHOLDER.test(path)) return notConnected()
    return undefined
  }
  return {
    subscribe: (l) => {
      listeners.add(l)
      return () => {
        listeners.delete(l)
      }
    },
    getSnapshot: () => state,
    load,
    loadRoom,
    loadSettlement,
    send: async (s, c) => {
      if (isNone(c.request)) return {}
      if (isMissing(c.request)) throw notConnected()
      const list = Array.isArray(c.request) ? c.request : [c.request]
      // 만들기는 만든 ID(06 4-0), 받은 초대 연결은 이제 내 호실 기록 ID(roomRecordId, 06 4-3 connect)를 돌려줘요
      let made: { id?: string; roomRecordId?: string | null } | undefined
      const before = state.rooms.find((r) => r.id === c.options.roomId)
      // 행동 뒤 그 호실의 정산도 다시 받을지: 정산 행동이거나, 정산을 받아 둔 호실(정산 화면에 들어갔음)이에요
      const touchesSettlement =
        before !== undefined &&
        (settlements.has(before.id) ||
          list.some((r) => isSettlementPath(before.id, r.path)))
      for (const r of list) {
        const e = placeholderError(c.options.roomId, r.path)
        if (e) throw e
      }
      try {
        for (const r of list) {
          // 연결 전 주소면 사진을 올리지 않고 http-client가 "연결 전"으로 안내해요(쓰이지 않을 업로드 표를 받지 않게)
          let body = r.body
          if (isConnected("POST", r.path)) {
            if (r.redactedPhoto) {
              const [redactedUpload] = await photoUploads.upload(
                c.options.roomId,
                [r.redactedPhoto],
              )
              if (!redactedUpload)
                throw new Error("가린 사본을 올리지 못했어요.")
              body = { redactedUpload }
            } else if (r.photos) {
              body = {
                ...(r.body as Record<string, unknown>),
                uploadTickets: await photoUploads.upload(
                  c.options.roomId,
                  r.photos,
                ),
              }
            }
          }
          made = await request<typeof made>("POST", r.path, {
            body,
            idempotencyKey: r.idempotencyKey,
          })
        }
      } catch (e) {
        // 상대가 먼저 점검을 시작했으면 그 점검을 다시 받아 열어요(06 4-7 INSPECTION_EXISTS "그쪽으로 열게요")
        // 정산도 같아요(06 4-8 SETTLEMENT_EXISTS): 호실의 정산을 다시 받아 그 정산을 열어요(#442)
        // 그사이 상대가 먼저 행동해 지금 상태와 맞지 않으면(INVALID_STATE, 예: 세입자가 먼저 답한 거주 종료 요청)
        // 호실을 다시 받아 지금 버튼으로 그려요(#445). 혼자 잠그기가 SOLO_NOT_ALLOWED면(그사이 상대가 연결·행동함) 같은 이유로
        // 다시 받아 [혼자 잠그기]를 지금 상태로 그려요(#504)
        if (
          e instanceof ApiError &&
          (e.code === "INSPECTION_EXISTS" ||
            e.code === "SETTLEMENT_EXISTS" ||
            e.code === "INVALID_STATE" ||
            e.code === "SOLO_NOT_ALLOWED") &&
          before
        )
          await Promise.all([
            loadRoom(s, before.id).catch(() => {}),
            touchesSettlement ? loadSettlement(s, before.id) : undefined,
          ])
        // 사진 행동은 여러 장을 한 장씩 보내요. 중간에 실패하면(그사이 지움 ALREADY_ERASED·없는 사진 등, 06 4-5) 앞 사진은
        // 이미 바뀌었으니 호실을 다시 받아 수리 건 상세도 다시 읽고 지금 사진 상태로 그려요(#543)
        else if (before && list.some((r) => isPhotoAction(r.path)))
          await loadRoom(s, before.id).catch(() => {})
        // 받은 초대 연결·거절이 더는 받을 수 없는 초대로 거절되면(이미 답함·번호가 바뀜·없는 자리) 받은 초대만 다시 받아
        // 목록에서 빼요(06 5장 INVALID_STATE "다시 불러올게요"). 번호가 다르면(PHONE_MISMATCH) 서버 문구로 안내만 해요
        if (
          e instanceof ApiError &&
          (e.code === "INVALID_STATE" || e.code === "NOT_FOUND") &&
          list.some((r) => r.path.startsWith(endpoints.invitations + "/"))
        )
          await loadInvitations(s).catch(() => {})
        throw e
      }
      // 보내기는 이미 성공했어요. 다시 받기(목록·상세)가 실패해도 실패로 돌려주지 않아요
      // (같은 기록을 다시 보내 두 번 만들지 않게). 새 호실은 그 화면에 들어갈 때 상세로 받고(loadRoom), 그때 실패하면 알려요.
      // 아는 호실의 행동이면 그 호실만 다시 받아요(#293 리뷰). 다만 호실 상태가 바뀌면(거주 종료 등) 목록에만 있는
      // nextStep도 바뀌니 목록도 다시 받아요. 모르는 호실(새로 만듦·연결 수락)도 목록을 다시 받아요
      const refresh = async () => {
        if (!before || c.options.connecting) return load(s)
        // 정산은 그 호실 것만 다시 받아요(#509). 호실 받기가 실패해도 정산은 받아요
        const [room] = await Promise.allSettled([
          loadRoom(s, before.id),
          touchesSettlement ? loadSettlement(s, before.id) : undefined,
        ])
        if (room.status === "rejected") throw room.reason
        const after = state.rooms.find((r) => r.id === before.id)
        if (after?.status !== before.status) await load(s)
      }
      await refresh().catch(() => {})
      return { id: made?.id ?? made?.roomRecordId ?? undefined }
    },
  }
}
