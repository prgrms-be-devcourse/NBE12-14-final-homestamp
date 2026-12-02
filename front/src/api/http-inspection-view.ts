import type {
  Ack,
  Inspection,
  InspectionSession,
  PartPhoto,
  Role,
} from "@/data/demo"
import type {
  InspectionAction,
  InspectionItemAction,
  PhotoAction,
} from "./actions"
import { endpoints } from "./endpoints"
import type { HttpRequest } from "./http-client"
import { type ServerSupplement, supplementsOf } from "./http-supplements"
import { seoulDate } from "./http-rooms"
import { reaskedAtOf } from "@/lib/reask"
import {
  photoSrc,
  type PhotoUrls,
  type ServerPhotoCard,
} from "./http-repair-view"

// 점검 상세(GET /api/inspections/{id}, 06 4-7)의 서버 모양. 칸 이름은 백엔드 InspectionDetail과 같아요.
// 입주(#357)·퇴거(#660) 점검을 같은 모양으로 받아요. 퇴거 점검의 나란히 보기(sideBySide, INSP-3b)는 부위 묶음과 표시만 꺼내요
// (기록 자체는 입주 점검 상세·수리 건 목록에서 받은 것을 ID로 찾아 써요. 보이는 범위가 같아요, 06 4-7)
type ServerSide = "TENANT" | "LANDLORD"
type AckState = "PENDING" | "ACK" | "NEED_MORE" | "DISPUTE" | "UNCONFIRMED"
type InspectionStatus = "DRAFT" | "REQUESTED" | "LOCKED"

export interface InspectionItemBody {
  id: string
  status: AckState
  addedBy: ServerSide
  addedAfterLock: boolean
  addedAfterEnd: boolean
  createdAt: string
  version: {
    no: number
    roomPartId: string
    partName: string
    description: string
  }
  // 항목 사진 카드(06 4-5 PhotoCard, sortOrder 순). 지운 사진은 흔적(erased)으로 와요
  photos: ServerPhotoCard[]
  nextRerequestAt: string | null
  // 이 항목에 남은 보충(남긴 순서, 06 4-7, #728). 설명은 사진만 보충했으면 null
  supplements?: ServerSupplement[]
  availableActions: string[]
}

export interface InspectionDetailBody {
  id: string
  roomRecordId: string
  kind: "MOVE_IN" | "MOVE_OUT"
  status: InspectionStatus
  mySide: ServerSide
  authorSide: ServerSide
  late: boolean
  lockedAt: string | null
  lockReason: "ALL_RESOLVED" | "NO_ITEMS" | "SOLO" | null
  createdAt: string
  asOf: string | null
  items: InspectionItemBody[]
  counterpartCanRequestAt: string
  availableActions: string[]
  // 퇴거 점검만. 입주 점검이면 null(06 4-7 sideBySide)
  sideBySide?: {
    parts: {
      roomPartId: string
      partName: string
      mark: "PREEXISTING" | "DURING_STAY" | null
      moveInItems: { id: string }[]
      repairCases: { id: string }[]
      moveOutItemIds: string[]
    }[]
  } | null
  // 부위 사진 묶음(06 4-7 part-photos, 남긴 순서). 남길 때마다 한 묶음이고, 이 사람이 볼 사진이 없는 묶음은 오지 않아요
  partPhotos?: PartPhotosBody[]
}

export interface PartPhotosBody {
  roomPartId: string
  partName: string
  addedBy: ServerSide
  createdAt: string
  description: string | null
  photos: ServerPhotoCard[]
}

// 호실 경과(GET /api/rooms/{id}/timeline, 06 4-3)에서 점검 ID를 찾는 데 쓰는 칸만
interface TimelineBody {
  items: {
    type: string
    target: { kind: string; id: string } | null
    payload: Record<string, unknown> | null
  }[]
}

const toRole = (s: ServerSide): Role => (s === "TENANT" ? "임차인" : "임대인")

const ACK: Record<AckState, Ack> = {
  PENDING: "확인 대기",
  ACK: "확인됨",
  NEED_MORE: "보충 요청",
  DISPUTE: "이견",
  UNCONFIRMED: "상대 미확인",
}

const STATUS: Record<InspectionStatus, InspectionSession["status"]> = {
  DRAFT: "작성 중",
  REQUESTED: "확인 요청",
  LOCKED: "잠김",
}

// 서버가 주는 행동 이름은 API 끝 단어와 같아요(06 4-0). 화면에 버튼이 있는 것만 남겨요.
const INSPECTION_ACTIONS: readonly InspectionAction[] = [
  "items",
  "part-photos",
  "request-confirm",
  "confirm-all",
  "lock-alone",
  "finish",
]
const ITEM_ACTIONS: readonly InspectionItemAction[] = ["respond", "supplement"]
const only = <A extends string>(list: readonly A[], names: readonly string[]) =>
  names.filter((n): n is A => (list as readonly string[]).includes(n))

// 이 호실의 입주·퇴거 점검 ID. 점검을 ID로 찾는 API가 없어, 경과의 점검 시작 줄(START_INSPECTION, kind)에서 찾아요.
// 경과는 보는 사람에게 보이는 범위라, 공유를 그만둔 뒤 상대가 시작한 점검은 나오지 않아요(점검 상세도 404).
export function inspectionIdInTimeline(
  timeline: TimelineBody,
  kind: "MOVE_IN" | "MOVE_OUT",
): string | null {
  const start = timeline.items.find(
    (i) =>
      i.type === "START_INSPECTION" &&
      i.target?.kind === "INSPECTION" &&
      i.payload?.kind === kind,
  )
  return start?.target?.id ?? null
}

export function moveInInspectionId(timeline: TimelineBody): string | null {
  return inspectionIdInTimeline(timeline, "MOVE_IN")
}

// 점검 항목 사진 행동(06 4-5). 개인정보 사진 지우기(erase, PHO-5)도 수리 건(#726)과 같이 꺼내요
const PHOTO_ACTIONS: readonly PhotoAction[] = [
  "hide-on-link",
  "show-on-link",
  "mark-wrong",
  "unmark-wrong",
  "erase",
]
// 항목 사진 카드 → 화면 사진(순번 키 "0"·"1"…)과 서버 값. 사진 행동은 서버 사진 ID로 보내고 버튼은 카드의 availableActions로만
// 그려요(06 4-5 PHO-3·9). 숨김·잘못 올림 표시는 화면이 세지 않고 서버 값을 옮겨요. 지운 사진은 흔적만 그리고 행동이 없어 빼요(수리 건과 같음)
function itemPhotosOf(
  cards: readonly ServerPhotoCard[],
  mySide: ServerSide,
  urls: PhotoUrls,
): Pick<
  Inspection,
  "photos" | "serverPhotos" | "hiddenPhotos" | "wrongPhotos"
> {
  const sorted = [...cards].sort((a, b) => a.sortOrder - b.sortOrder)
  const live = sorted
    .map((c, n) => ({ c, n, key: String(n) }))
    .filter((x) => !x.c.erased)
  const hidden = live.filter((x) => x.c.hiddenOnLink).map((x) => x.key)
  const wrong = live.filter((x) => x.c.markedWrongAt).map((x) => x.n)
  return {
    photos: sorted.map((c) => photoSrc(c, urls)),
    serverPhotos: Object.fromEntries(
      live.map(({ c, key }) => [
        key,
        {
          id: c.id,
          mine: c.uploadedBy === mySide,
          availableActions: only(PHOTO_ACTIONS, c.availableActions),
        },
      ]),
    ),
    ...(hidden.length ? { hiddenPhotos: hidden } : {}),
    ...(wrong.length ? { wrongPhotos: wrong } : {}),
  }
}
// 점검 상세에서 주소를 받을 사진 ID(지운 사진은 주소를 받지 않아요). view-urls는 같은 ID를 거절해 한 번씩만 보내요
export const inspectionPhotoIdsOf = (b: InspectionDetailBody) => [
  ...new Set(
    [...b.items, ...(b.partPhotos ?? [])].flatMap((i) =>
      i.photos.filter((c) => !c.erased).map((c) => c.id),
    ),
  ),
]

// 서버 점검 → 화면 모델(호실의 점검 머리 + 항목들). urls: 사진 썸네일 주소(view-urls로 받아 넘겨요, 없으면 "불러오지 못함")
export function inspectionFromDetail(
  b: InspectionDetailBody,
  urls: PhotoUrls = new Map(),
): {
  session: InspectionSession
  items: Inspection[]
  partPhotos: PartPhoto[]
} {
  const kind = b.kind === "MOVE_IN" ? "in" : "out"
  // 하자 기록 없음: 확인 요청 뒤 기준 측이 쓴 항목이 하나도 없음. 확인하는 쪽(상대 측)이 답할 항목 수와 같고(06 4-7 confirm-all, #291),
  // 기준 측이 봐도 같은 값이에요(자기 항목 수, #357 리뷰). 상대가 더한 항목은 세지 않아요
  const baseItems = b.items.filter((i) => i.addedBy === b.authorSide)
  const session: InspectionSession = {
    author: toRole(b.authorSide),
    status: STATUS[b.status],
    startedAt: b.createdAt,
    noDefects: b.status !== "DRAFT" && baseItems.length === 0,
    lateOn: b.late ? seoulDate(b.createdAt) : undefined,
    server: {
      id: b.id,
      availableActions: only(INSPECTION_ACTIONS, b.availableActions),
      lockedAt: b.lockedAt,
      lockReason: b.lockReason,
      counterpartCanRequestAt: b.counterpartCanRequestAt,
      asOf: b.asOf,
      ...(b.sideBySide
        ? {
            sideBySide: b.sideBySide.parts.map((p) => ({
              roomPartId: p.roomPartId,
              partName: p.partName,
              mark: p.mark,
              moveInItemIds: p.moveInItems.map((i) => i.id),
              repairCaseIds: p.repairCases.map((r) => r.id),
              moveOutItemIds: p.moveOutItemIds,
            })),
          }
        : {}),
    },
  }
  const items = b.items.map((i): Inspection => ({
    id: i.id,
    roomId: b.roomRecordId,
    kind,
    // 서버 항목에는 제목이 없어요(부위 + 설명, 03 H). 제목 자리에 부위 이름을 써요
    title: i.version.partName,
    zone: i.version.partName,
    description: i.version.description,
    // 사진 주소는 사진 창구(POST /api/photos/view-urls)로 따로 받아요(#733)
    ...itemPhotosOf(i.photos ?? [], b.mySide, urls),
    ack: ACK[i.status],
    author: toRole(i.addedBy),
    art: "",
    late: b.late,
    afterEnd: i.addedAfterEnd,
    // 작성 중에 가려지는 것은 기준 측 항목뿐이에요. 상대가 작성 중에 더한 항목은 더할 때 기준 측에게 보이고 바로 답해요(06 4-7, #286)
    publication:
      b.status === "DRAFT" && i.addedBy === b.authorSide
        ? "draft"
        : "requested",
    version: i.version.no,
    reaskedAt: reaskedAtOf(i.nextRerequestAt),
    supplements: supplementsOf(i.supplements),
    // 부위 ID(06 4-7 version.roomPartId). 부위 고치기 창이 지금 부위로 써요(#356)
    roomPartId: i.version.roomPartId,
    server: {
      availableActions: only(ITEM_ACTIONS, i.availableActions),
      addedAfterLock: i.addedAfterLock,
    },
  }))
  // 부위 사진에는 서버 ID가 없어 점검 ID와 순서로 화면 ID를 만들어요. 제목 칸이 없어 부위 이름으로 써요(03 H "부위 사진")
  const partPhotos = (b.partPhotos ?? []).map((p, n): PartPhoto => ({
    id: `${b.id}:part:${n}`,
    roomId: b.roomRecordId,
    kind,
    zone: p.partName,
    roomPartId: p.roomPartId,
    title: `${p.partName} 부위 사진`,
    description: p.description ?? "",
    photos: [...p.photos]
      .sort((x, y) => x.sortOrder - y.sortOrder)
      .map((c) => photoSrc(c, urls)),
    author: toRole(p.addedBy),
    recordedAt: new Date(p.createdAt).toLocaleString("ko-KR"),
    late: b.late,
  }))
  return { session, items, partPhotos }
}

// 점검 상세(GET /api/inspections/{id})
export const getInspection = (request: HttpRequest, id: string) =>
  request<InspectionDetailBody>("GET", endpoints.inspection(id))
