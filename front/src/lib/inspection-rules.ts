import {
  uid,
  type DemoState,
  type FactCorrection,
  type Inspection,
  type InspectionSession,
  type Role,
  type Room,
} from "@/data/demo"
import { factRequestName, nowText, roomSoloReason } from "@/lib/repair-rules"
import { isLateMoveInInspection, todayKey } from "@/lib/workflows"
import {
  assertSeenVersion,
  bumpVersion,
  versionOf,
  VERSION_CONFLICT_MESSAGE,
} from "@/lib/versions"
import { sideText } from "@/lib/words"
import { assertCanReask, newEvidence } from "@/lib/reask"
import { declineCorrection, resubmitCorrection } from "@/lib/corrections"

// 점검(상태와 규칙 H)과 정정(G). 잠긴 점검에는 정정만 덧붙이고, 원래 기록은 지우지 않습니다.
// 잠금 판단: 처음 점검 항목만 셉니다. 정정으로 추가 요청한 항목과 정정으로 삭제된 항목은 잠금 판단에서 뺍니다.
export const lockItems = (items: Inspection[]) =>
  items.filter((i) => !i.addRequest && !i.removed)
export function isInspectionLocked(items: Inspection[]) {
  const base = lockItems(items)
  return (
    base.length > 0 &&
    base.every((i) =>
      ["확인됨", "보충 요청", "이견", "상대 미확인"].includes(i.ack),
    )
  )
}
const item = (d: DemoState, id: string) => {
  const i = d.inspections.find((v) => v.id === id)
  if (!i) throw new Error("점검 항목을 찾을 수 없어요.")
  return i
}

// 고치기(상태와 규칙 G·H): 도장 전(작성 중, 또는 확인 요청 뒤 상대가 그 항목에 아직 답하지 않았고 점검도 잠기기 전)에는
// 바로 고쳐지고 이력만 남아요. 도장 뒤(그 항목에 상대가 맞아요·보류·이견으로 답했거나 점검이 잠김)에는
// 칸마다 '고친 내용'으로 남아 상대가 확인해야 바뀌어요. 같은 칸을 다시 고치면 이전 고친 내용은 '대체됨'으로 닫혀 이력에 남아요.
export function isItemStamped(d: DemoState, i: Inspection) {
  if (i.ack === "확인됨" || i.ack === "보충 요청" || i.ack === "이견")
    return true
  const room = d.rooms.find((r) => r.id === i.roomId)
  if (!room) return false
  const items = d.inspections.filter(
    (x) => x.roomId === i.roomId && x.kind === i.kind,
  )
  return inspectionStatus(room, items, i.kind) === "잠김"
}
function apply(
  i: Inspection,
  c: FactCorrection<string>,
  mode: "상대 확인" | "확인 전" = "상대 확인",
) {
  c.status = "반영"
  c.mode = mode
  c.decidedAt = nowText()
  c.wait = undefined
  if (["제목", "설명", "부위"].includes(c.field)) {
    bumpVersion(i)
    // 도장 뒤 이견·미확인이던 항목의 내용이 바뀌면: 이전 이견은 이력(disputes·이 고친 내용)에 남기고, 새 내용은 다시 확인을 받아요.
    if (
      mode === "상대 확인" &&
      ["이견", "보충 요청", "상대 미확인"].includes(i.ack)
    ) {
      const last = i.disputes?.at(-1)
      c.priorDispute = last
        ? `${sideText(last.by)} 이견 · ${last.reason} · ${last.at}`
        : "상대 미확인"
      i.ack = "확인 대기"
      i.wait = undefined
    }
  }
  if (c.field === "부위") {
    i.zone = c.to
    if (c.toPartId) i.roomPartId = c.toPartId
  } else if (c.field === "제목") i.title = c.to
  else if (c.field === "설명") i.description = c.to
  // 항목 삭제는 두지 않아요(decisions 늘 지키는 원칙 1). removed는 예전 기록 표시용이에요.
  else if (c.field === "빠진 하자 추가") {
    i.ack = "확인됨"
    i.solo = false
  }
}
const editable = (i: Inspection) =>
  !i.removed && (!i.addRequest || i.addRequest.status === "반영")
function newRequest(
  i: Inspection,
  role: Role,
  field: string,
  from: string,
  to: string,
  reason: string,
  toPartId?: string,
) {
  const list = i.corrections || []
  if (
    list.some(
      (c) =>
        c.status === "확인 대기" &&
        c.field === field &&
        (field === "부위" && toPartId && c.toPartId
          ? c.toPartId === toPartId
          : c.to === to),
    )
  )
    throw new Error("같은 내용으로 고친 내용이 이미 확인을 기다리고 있어요.")
  const at = nowText()
  list.forEach((c) => {
    if (c.status === "확인 대기" && c.field === field) {
      c.status = "대체됨"
      c.decidedAt = at
      c.wait = undefined
    }
  })
  const c: FactCorrection<string> = {
    id: uid(),
    by: role,
    field,
    from,
    to,
    reason: reason.trim(),
    at,
    status: "확인 대기",
    baseVersion: versionOf(i),
  }
  i.corrections = [...list, c]
  return c
}
// [고치기]: 제목·설명·부위 중 바뀐 칸마다 고친 내용 하나
export function requestItemEdits(
  d: DemoState,
  role: Role,
  id: string,
  // roomPartId: 고른 부위(06 4-3). 이름이 같은 부위도 있어 ID가 있으면 ID로 바뀌었는지 봐요
  next: {
    title: string
    description: string
    zone: string
    roomPartId?: string
  },
  reason: string,
) {
  const i = item(d, id)
  if (i.author !== role)
    throw new Error(
      "고치기는 처음 기록한 쪽만 할 수 있어요. 빠진 하자는 누구든 추가 요청할 수 있어요.",
    )
  if (!editable(i)) throw new Error("고칠 수 없는 항목이에요.")
  const title = next.title.trim(),
    description = next.description.trim()
  if (!title || !description) throw new Error("제목과 설명을 입력해 주세요.")
  const waiting = (field: string, to: string) =>
    i.corrections?.some(
      (c) =>
        c.status === "확인 대기" &&
        c.field === field &&
        (field === "부위" && next.roomPartId && c.toPartId
          ? c.toPartId === next.roomPartId
          : c.to === to),
    )
  const partChanged =
    next.roomPartId && i.roomPartId
      ? next.roomPartId !== i.roomPartId
      : next.zone !== i.zone
  const changes = (
    [
      ["제목", i.title, title],
      ["설명", i.description, description],
      ["부위", i.zone, next.zone],
    ] as const
  ).filter(
    ([f, a, b]) => (f === "부위" ? partChanged : a !== b) && !waiting(f, b),
  )
  // 부위 고친 내용에는 새 부위 ID를 같이 남겨요(반영할 때 기록의 roomPartId도 바꿔요)
  const withPart = (c: FactCorrection<string>) => {
    if (c.field === "부위") c.toPartId = next.roomPartId
    return c
  }
  if (!changes.length) throw new Error("바뀐 내용이 없어요.")
  if (i.publication === "draft") {
    // 작성 중(상대에게 보이기 전, 등록 이전 단계)에는 바로 고쳐지고 이력만 남아요.
    i.edits = [
      ...(i.edits || []),
      {
        by: role,
        at: nowText(),
        titleBefore: i.title,
        titleAfter: title,
        before: i.description,
        after: description,
      },
    ]
    i.title = title
    i.description = description
    i.zone = next.zone
    if (next.roomPartId) i.roomPartId = next.roomPartId
    bumpVersion(i)
    return []
  }
  if (!isItemStamped(d, i)) {
    // 확인 요청은 보냈지만 상대가 이 항목에 아직 답하지 않았고 점검도 잠기기 전: 바로 고쳐지고 이력에 '확인 전에 고침'으로 남아요.
    return changes.map(([field, from, to]) => {
      const c = withPart(
        newRequest(i, role, field, from, to, reason, next.roomPartId),
      )
      apply(i, c, "확인 전")
      return c
    })
  }
  if (!reason.trim()) throw new Error("왜 바꾸는지 적어 주세요.")
  return changes.map(([field, from, to]) =>
    withPart(newRequest(i, role, field, from, to, reason, next.roomPartId)),
  )
}
// 빠진 하자 추가: 누구든(상대 쪽도) 요청, 상대 쪽 확인이 있어야 항목이 돼요(미응답이어도 혼자 반영하지 않음)
export function requestAdd(
  d: DemoState,
  room: Room,
  role: Role,
  kind: "in" | "out",
  data: {
    zone: string
    roomPartId?: string
    title: string
    description: string
    photos: string[]
  },
  reason: string,
) {
  if (!data.title.trim() || !data.description.trim())
    throw new Error("하자 제목과 설명을 입력해 주세요.")
  if (!reason.trim()) throw new Error("사유를 입력해 주세요.")
  const c: FactCorrection<string> = {
    id: uid(),
    by: role,
    field: "빠진 하자 추가",
    from: "기록 없음",
    to: `${data.zone} · ${data.title.trim()}`,
    reason: reason.trim(),
    at: nowText(),
    status: "확인 대기",
  }
  const i: Inspection = {
    id: uid(),
    roomId: room.id,
    kind,
    roomPartId: data.roomPartId,
    zone: data.zone,
    title: data.title.trim(),
    description: data.description.trim(),
    photos: data.photos,
    ack: "확인 대기",
    author: role,
    art: "wall",
    publication: "requested",
    late: kind === "in" && isLateMoveInInspection(room),
    afterEnd: room.status !== "거주 중",
    addRequest: c,
  }
  d.inspections.push(i)
  return i
}
// 덧붙이기: 사진 추가(상대 확인 없이 남고 '확인 뒤 추가' 표시), 잘못 올린 사진 표시(PHO-9, 올린 사람만 붙이고 뗌)
export function addItemPhotos(
  d: DemoState,
  role: Role,
  id: string,
  photos: string[],
) {
  const i = item(d, id)
  if (i.author !== role)
    throw new Error("처음 기록한 쪽만 이 항목에 사진을 더할 수 있어요.")
  if (i.removed) throw new Error("고치기로 빠진 항목이에요.")
  if (!photos.length) throw new Error("더할 사진을 골라 주세요.")
  i.photos = [...i.photos, ...photos]
  i.photoAdds = [
    ...(i.photoAdds || []),
    {
      by: role,
      at: nowText(),
      count: photos.length,
      afterConfirm: i.ack === "확인됨",
    },
  ]
}
export function toggleItemWrongPhoto(
  d: DemoState,
  role: Role,
  id: string,
  index: number,
) {
  const i = item(d, id)
  if (i.author !== role)
    throw new Error("올린 사람만 잘못 올린 사진 표시를 붙이거나 뗄 수 있어요.")
  i.wrongPhotos = i.wrongPhotos?.includes(index)
    ? i.wrongPhotos.filter((n) => n !== index)
    : [...(i.wrongPhotos || []), index]
}
function findCorrection(i: Inspection, cid: string) {
  const c =
    i.addRequest?.id === cid
      ? i.addRequest
      : i.corrections?.find((v) => v.id === cid)
  if (!c) throw new Error("고친 내용을 찾을 수 없어요.")
  return c
}
export function answer(
  d: DemoState,
  role: Role,
  id: string,
  cid: string,
  accept: boolean,
  reason = "",
  kind: "보류" | "이견" = "이견",
) {
  const i = item(d, id)
  const c = findCorrection(i, cid)
  if (c.status === "대체됨") throw new Error(VERSION_CONFLICT_MESSAGE)
  if (c.status !== "확인 대기" || c.by === role)
    throw new Error("상대가 고친 확인 대기 내용에만 답할 수 있어요.")
  if (accept) {
    c.decidedBy = role
    pinLock(d, i)
    apply(i, c)
  } else if (c === i.addRequest) {
    // 빠뜨린 하자 더하기는 새 기록이에요(03 H). 보류·이견이어도 항목으로 남고, 그 응답이 항목에 붙어요.
    if (!reason.trim()) throw new Error("사유를 입력해 주세요.")
    c.decidedBy = role
    pinLock(d, i)
    apply(i, c)
    i.ack = kind === "보류" ? "보충 요청" : "이견"
    i.disputes = [
      ...(i.disputes || []),
      { by: role, kind, reason: reason.trim(), at: nowText() },
    ]
  } else declineCorrection(c, role, kind, reason)
}
// [사진 더해서 다시 요청](점검 항목의 고친 내용)
export function resubmit(
  d: DemoState,
  role: Role,
  id: string,
  cid: string,
  data: { text: string; photos: string[] },
  now = Date.now(),
) {
  const i = item(d, id)
  resubmitCorrection(
    findCorrection(i, cid),
    role,
    i.corrections || [],
    data,
    now,
  )
}
// [모두 확인]: 이 항목에 상대가 고친 확인 대기 내용을 칸마다 확인
export function acceptAllItem(d: DemoState, role: Role, id: string) {
  const i = item(d, id)
  const ids = (i.corrections || [])
    .filter((c) => c.status === "확인 대기" && c.by !== role)
    .map((c) => c.id)
  if (!ids.length) throw new Error("확인할 고친 내용이 없어요.")
  ids.forEach((cid) => answer(d, role, id, cid, true))
}
export function withdraw(d: DemoState, role: Role, id: string, cid: string) {
  const i = item(d, id)
  const c = findCorrection(i, cid)
  if (c.status !== "확인 대기" || c.by !== role)
    throw new Error("상대가 답하기 전인 내 고친 내용만 거둘 수 있어요.")
  c.status = "철회"
  c.decidedAt = nowText()
  c.wait = undefined
}
// 남은 항목 모두 확인: 확인 창을 거쳐 항목마다 확인 행동으로 저장
// 서버에서 받은 항목은 서버의 미응답(확인 기다림·상대 미확인)과 응답 버튼으로 정해요. 화면 목록이 서버 대상과 다르면
// 서버가 VERSION_CONFLICT로 거절해요(06 4-7 confirm-all, #357 리뷰)
export function confirmableItems(items: Inspection[], role: Role) {
  return items.filter((i) =>
    i.server
      ? i.server.availableActions.includes("respond") &&
        (i.ack === "확인 대기" || i.ack === "상대 미확인")
      : i.author !== role &&
        i.ack === "확인 대기" &&
        i.publication !== "draft" &&
        !i.addRequest &&
        !i.removed &&
        !i.solo,
  )
}
// 잠긴 점검은 잠긴 채로 둬요: 항목이 다시 확인 대기가 되어도(고친 내용 반영, 보충하고 다시 요청) 점검 잠금은 풀리지 않게 상태를 고정해요.
function pinLock(d: DemoState, i: Inspection) {
  const room = d.rooms.find((r) => r.id === i.roomId)
  const m = room && sessionOf(room, i.kind)
  if (
    room &&
    m &&
    m.status !== "잠김" &&
    inspectionStatus(
      room,
      d.inspections.filter((x) => x.roomId === i.roomId && x.kind === i.kind),
      i.kind,
    ) === "잠김"
  )
    m.status = "잠김"
}
// 응답할 수 있는 항목: 그 항목을 쓰지 않은 쪽, 확인 요청으로 보인 뒤, 빠진 하자 추가가 확인 대기가 아님, 지워지지 않음
const answerable = (i: Inspection, role: Role) =>
  i.author !== role &&
  i.publication !== "draft" &&
  !i.solo &&
  !i.removed &&
  (!i.addRequest || i.addRequest.status === "반영")
// 항목 하나 확인: 본 모습 번호가 지금과 다르면 다시 보게 해요(REP-7d·7j).
// 보류·이견·확인 없음이던 항목도 정산 완료 전까지 맞아요로 답할 수 있어요(03 G '나중에 답 바꾸기', 03 H '잠긴 뒤').
export function confirmItem(
  d: DemoState,
  role: Role,
  id: string,
  seenVersion?: number,
) {
  const i = item(d, id)
  if (!answerable(i, role) || i.ack === "확인됨")
    throw new Error("확인할 수 없는 항목이에요.")
  assertSeenVersion(i, seenVersion)
  const prev = i.disputes?.filter((x) => !x.closed).at(-1)
  if (prev) prev.closed = true
  i.ack = "확인됨"
  i.wait = undefined
}
// 항목 응답 [아니에요 · 더 필요해요]: 보류(더 필요한 게 있어요) 또는 이견(사실과 달라요), 사유 필수(INSP-1)
export function respondItem(
  d: DemoState,
  role: Role,
  id: string,
  type: "보류" | "이견",
  reason: string,
) {
  const i = item(d, id)
  if (!answerable(i, role)) throw new Error("답할 수 없는 항목이에요.")
  if (i.ack === "확인됨")
    throw new Error("맞아요로 답한 기록은 되돌리지 않아요.")
  if (!reason.trim()) throw new Error("사유를 입력해 주세요.")
  pinLock(d, i)
  i.ack = type === "보류" ? "보충 요청" : "이견"
  i.wait = undefined
  i.disputes = [
    ...(i.disputes || []),
    { by: role, kind: type, reason: reason.trim(), at: nowText() },
  ]
}
// [보충하고 다시 확인 요청]: 그 항목을 쓴 쪽이 새 사진이나 설명을 더해 다시 확인을 요청해요. 잠긴 뒤에도 돼요(08 9장).
export function supplementItem(
  d: DemoState,
  role: Role,
  id: string,
  data: { text: string; photos: string[] },
  now = Date.now(),
) {
  const i = item(d, id)
  if (i.author !== role) throw new Error("보충은 그 항목을 쓴 쪽이 해요.")
  if (i.ack !== "보충 요청" && i.ack !== "이견")
    throw new Error("보충 요청이나 이견을 받은 항목에만 다시 요청할 수 있어요.")
  const { text, photos } = newEvidence(data, {
    texts: [i.description, ...(i.supplements || []).map((s) => s.text)],
    photos: i.photos,
  })
  assertCanReask(i.reaskedAt, now)
  pinLock(d, i)
  i.disputes = i.disputes?.map((x) => ({ ...x, closed: true }))
  i.supplements = [
    ...(i.supplements || []),
    { text, photos: photos.length, at: nowText() },
  ]
  i.photos = [...i.photos, ...photos]
  i.ack = "확인 대기"
  i.reaskedAt = new Date(now).toISOString()
}
export function confirmAll(
  d: DemoState,
  role: Role,
  ids: string[],
  seen: Record<string, number> = {},
) {
  ids.forEach((id) => {
    const i = item(d, id)
    // 서버 항목은 상대 미확인도 늦게 확인할 수 있어요(confirmableItems와 같은 대상)
    const unanswered =
      i.ack === "확인 대기" || (Boolean(i.server) && i.ack === "상대 미확인")
    if (i.author === role || !unanswered)
      throw new Error("확인할 수 없는 항목이 있어요.")
    assertSeenVersion(i, seen[id])
    i.ack = "확인됨"
    i.wait = undefined
    d.events.unshift({
      id: uid(),
      roomId: i.roomId,
      text: `${i.title} · 점검 확인(남은 항목 모두 확인)`,
      by: role,
      at: nowText(),
      target: { kind: "inspection", id: i.id },
    })
  })
}

// 시연 전용 시간 경과: 요청 → 48시간 재통지 → 24시간 상대 미확인
export interface InspectionWait {
  itemId: string
  cid?: string
  label: string
  stage?: "재통지" | "미확인"
}
export function inspectionWaits(items: Inspection[]): InspectionWait[] {
  const list: InspectionWait[] = []
  items.forEach((i) => {
    if (
      i.ack === "확인 대기" &&
      i.publication !== "draft" &&
      !i.solo &&
      !i.addRequest &&
      !i.removed
    )
      list.push({
        itemId: i.id,
        label: `${i.title} · 점검 확인 요청`,
        stage: i.wait,
      })
    ;[
      ...(i.corrections || []),
      ...(i.addRequest ? [i.addRequest] : []),
    ].forEach((c) => {
      if (c.status === "확인 대기")
        list.push({
          itemId: i.id,
          cid: c.id,
          label: `${i.title} · ${c.field === "빠진 하자 추가" ? `${c.field} 확인 요청` : factRequestName(c.field)}`,
          stage: c.wait,
        })
    })
  })
  return list
}
export function advance(d: DemoState, w: InspectionWait) {
  const i = item(d, w.itemId)
  if (!w.cid) {
    i.wait = i.wait ? "미확인" : "재통지"
    if (i.wait === "미확인") i.ack = "상대 미확인"
    return
  }
  const c = findCorrection(i, w.cid)
  if (!c.wait) {
    c.wait = "재통지"
    return
  }
  // 고친 내용은 미응답이어도 반영하지 않아요(지금 기록 유지, 상대 미확인 표시만).
  c.wait = "미확인"
}

/* ── 점검 전체 단위(입주·퇴거 각각 호실당 하나, 상태와 규칙 H) ── */
export type MoveInStatus = "없음" | "작성 중" | "확인 요청" | "잠김"
type Kind = "in" | "out"
const sessionKey = (kind: Kind) =>
  kind === "in" ? ("moveIn" as const) : ("moveOut" as const)
export const sessionOf = (room: Room, kind: Kind) => room[sessionKey(kind)]
export const kindLabel = (kind: Kind) => (kind === "in" ? "입주" : "퇴거")
// 잠기기 전 하자 더하기 버튼이 '빠뜨린 하자 더하기' 창(부위·설명·사진)을 여는지. 아니면 기록 창(부위 사진·하자)이에요.
// 서버는 점검이 있는 동안 누구든 항목을 더하게 해요(06 4-7 INSP-1d·1e). 작성 중 기준 측만 기록 창을 쓰고,
// 작성 중 상대와 확인 요청 뒤 양쪽은 이 창을 써요
export function addsMissingDefect(
  status: ReturnType<typeof inspectionStatus>,
  mine: boolean,
) {
  return status === "확인 요청" || (status === "작성 중" && !mine)
}
// 더한 항목(·확인 요청)에 답할 상대가 있는지. 백엔드 InspectionSight.reachable과 같은 기준이에요:
// 공유 중단이 없고(어느 쪽이든) 상대가 연결됨(connected)이거나 초대됨(invited)일 때만 확인 요청이 열려요.
// 상대 없음·거절·탈퇴·공유 중단이면 none(06 4-7 items·request-confirm "받을 상대가 없으면 열지 않음", 03 1-4 ⑥).
// 서버 값(room.server)이 없으면 화면 연결 상태로 봐요
export type ConfirmReach = "connected" | "invited" | "none"
export function confirmReach(room: Room): ConfirmReach {
  const s = room.server
  if (
    room.counterpartLeft ||
    s?.myStatus === "SHARING_STOPPED" ||
    s?.counterpartStatus === "SHARING_STOPPED"
  )
    return "none"
  if (s)
    return s.counterpartStatus === "CONNECTED"
      ? "connected"
      : s.counterpartStatus === "INVITED"
        ? "invited"
        : "none"
  return room.connection === "연결됨"
    ? "connected"
    : room.connection === "초대됨"
      ? "invited"
      : "none"
}
// 더한 하자에 누가 언제 답하는지 한 문장(HTTP 안내). 받을 상대가 없으면 오지 않을 답을 기다리지 않게 사실만 적어요(03 1-4 ⑦)
export function addedItemAnswerText(reach: ConfirmReach) {
  if (reach === "connected")
    return "더한 하자는 상대에게 바로 보이고, 상대가 맞아요·보류·이견으로 답해요."
  // 초대된 상대는 연결 전에도 기록 링크로 볼 수 있어요(06 ROOM-4c). 답은 연결한 뒤에 해요
  if (reach === "invited")
    return "초대한 상대는 연결 전에도 기록 링크로 볼 수 있고, 연결한 뒤에 맞아요·보류·이견으로 답할 수 있어요."
  // 지금 상태만 말해요. 앞서 보낸 확인 요청이 갔는지는 지금 상태로 알 수 없어요(공유 중단 전에 갔을 수 있음)
  return "지금은 확인을 받을 상대가 없어, 지금 더하는 하자에는 확인 요청이 가지 않아요. 기록은 그대로 남아요."
}
// [점검 확인 요청] 확인 창 설명(UX-1). 받을 상대가 없으면(상대 없음·번호만·거절·탈퇴·공유 중단) 서버는 응답 요청·통지를
// 만들지 않고 점검 상태만 바꿔요. 그때는 기다림을 약속하지 않고 지금 할 수 있는 혼자 잠그기를 알려요
export function requestConfirmText(reach: ConfirmReach) {
  if (reach === "connected")
    return "상대에게 확인 요청이 가요. 요청한 뒤에는 상대가 항목마다 확인하거나 이견을 남길 수 있어요."
  if (reach === "invited")
    return "초대한 상대에게 확인 요청이 열려요. 상대는 연결 전에도 기록 링크로 볼 수 있고, 연결한 뒤에 항목마다 확인하거나 이견을 남길 수 있어요."
  return "지금은 확인할 상대가 없어 요청이 상대에게 가지 않아요. 점검은 확인 요청 상태가 되고, 그다음 ‘혼자 점검 잠그기’로 지금 기록을 잠글 수 있어요."
}
// 서버가 [혼자 점검 잠그기]를 줄 때 붙이는 한 줄(UX-1)
export function lockAloneText(reach: ConfirmReach) {
  if (reach === "none")
    return "지금은 확인할 상대가 없어 확인 요청이 가지 않았어요. ‘혼자 점검 잠그기’로 지금 기록을 잠글 수 있어요. 남은 항목은 확인 없음으로 남아요."
  return "기다리지 않고 잠글 수 있어요. 남은 항목은 확인 없음으로 남아요."
}
// [혼자 점검 잠그기] 확인 창 설명(UX-1). 받을 상대가 없으면 "상대가 답하지 않은"이라고 쓰지 않아요
export function lockAloneDialogText(reach: ConfirmReach) {
  if (reach === "none")
    return "확인할 상대 없이 지금 기록으로 점검을 잠가요. 확인받지 못한 항목은 확인 없음으로 남아요."
  return "기다리지 않고 점검을 잠가요. 상대가 답하지 않은 항목은 확인 없음으로 남아요."
}
// 입주 점검 진행 막대 이름(UX-1). 단계 수와 지금 단계 계산은 그대로이고, 받을 상대가 없으면 3단계를 혼자 잠그기로 불러요
export function inspectionSteps(reach: ConfirmReach) {
  return reach === "none"
    ? ["부위별 기록 작성", "확인 요청", "혼자 잠그기", "끝남"]
    : ["부위별 기록 작성", "상대 확인 요청", "확인 · 이견 정리", "끝남"]
}
// 빠뜨린 하자 창의 짧은 한 줄(테스트 피드백 16). 상대가 없으면 말하지 않아요(머리말 "혼자 기록"이 알려요)
export function addedItemShortText(reach: ConfirmReach) {
  if (reach === "connected") return "상대가 확인해요."
  if (reach === "invited") return "상대가 연결하면 확인해요."
  return ""
}
// 잠김: 확인 요청 뒤 모든 하자 항목이 확인·이견·상대 미확인으로 정리되거나, 하자 없이 요청해 '하자 기록 없음'으로 잠긴 경우
export function inspectionStatus(
  room: Room,
  items: Inspection[],
  kind: Kind,
): MoveInStatus {
  const m = sessionOf(room, kind)
  if (!m) return "없음"
  // 서버에서 받은 점검은 서버 상태 그대로예요. 잠금은 서버가 정해요(#326)
  if (m.server || m.status === "잠김") return m.status
  if (m.status === "확인 요청" && isInspectionLocked(items)) return "잠김"
  return m.status
}
// 점검 시작(POST /rooms/{id}/inspections와 같은 규칙): 입주 점검인데 입주일이 비어 있으면 시작하지 않아요(MOVE_IN_DATE_REQUIRED).
// 입주일보다 늦게 시작하면 시작한 날을 '입주 후 등록' 날짜로 남겨요(INSP-2a).
export const MOVE_IN_DATE_REQUIRED =
  "입주일을 먼저 알려 주세요. 입주 점검을 시작하려면 꼭 필요해요."
function newSession(room: Room, kind: Kind, role: Role): InspectionSession {
  if (kind === "in" && !room.since) throw new Error(MOVE_IN_DATE_REQUIRED)
  return {
    author: role,
    status: "작성 중",
    startedAt: nowText(),
    ...(kind === "in" && isLateMoveInInspection(room)
      ? { lateOn: todayKey() }
      : {}),
  }
}
// 입주일이 비어 있는 호실의 입주 점검 시작: 입주일 저장과 시작을 한 번에(같은 트랜잭션, 명세 4장 inspections의 moveInDate)
export function startInspection(
  d: DemoState,
  roomId: string,
  kind: Kind,
  role: Role,
  moveInDate?: string,
) {
  const room = d.rooms.find((r) => r.id === roomId)
  if (!room) throw new Error("호실을 찾을 수 없어요.")
  const key = sessionKey(kind)
  if (room[key])
    throw new Error(
      `${kindLabel(kind)} 점검은 호실에 하나예요. 이미 시작된 점검이 있어요.`,
    )
  if (kind === "in" && !room.since) {
    const date = (moveInDate ?? "").trim()
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(date)))
      throw new Error(MOVE_IN_DATE_REQUIRED)
    room.since = date
  }
  room[key] = newSession(room, kind, role)
}
// 먼저 작성한 쪽이 기준 기록 작성자가 됩니다. 하자는 작성 중에만 추가할 수 있고, 부위 사진은 확인 대상이 아니라 확인 요청 뒤에도 작성자가 올릴 수 있어요.
export function ensureAuthor(
  room: Room,
  kind: Kind,
  role: Role,
  photoOnly: boolean,
) {
  const key = sessionKey(kind)
  const m = room[key]
  if (!m) {
    room[key] = newSession(room, kind, role)
    return
  }
  if (m.author !== role)
    throw new Error(
      `${kindLabel(kind)} 점검은 호실에 하나예요. ${sideText(m.author)}이 기준 기록을 쓰고 있어요. 빠진 하자는 확인 요청 뒤 [+ 빠뜨린 하자 더하기]로 더해 주세요.`,
    )
  if (!photoOnly && m.status !== "작성 중")
    throw new Error("확인 요청을 보낸 뒤에는 [+ 빠뜨린 하자 더하기]로 더해요.")
}
// 점검 확인 요청: 작성자가 명시적으로 누를 때만. 작성 중 하자 전체가 한 번에 상대에게 보이고, 하자가 없으면 '하자 기록 없음'으로 잠깁니다.
export function requestInspectionAll(
  d: DemoState,
  roomId: string,
  kind: Kind,
  role: Role,
) {
  const room = d.rooms.find((r) => r.id === roomId)!
  const key = sessionKey(kind)
  if (!room[key]) room[key] = newSession(room, kind, role)
  const m = room[key]!
  if (m.author !== role || m.status !== "작성 중")
    throw new Error(
      `작성 중인 내 ${kindLabel(kind)} 점검만 확인 요청할 수 있어요.`,
    )
  const items = d.inspections.filter(
    (i) =>
      i.roomId === roomId &&
      i.kind === kind &&
      i.author === role &&
      !i.addRequest &&
      !i.removed,
  )
  items.forEach((i) => {
    i.publication = "requested"
    i.solo = false
    i.ack = "확인 대기"
  })
  m.requestedAt = nowText()
  // 하자가 없어도 '하자 기록 없음'으로 상대에게 확인 요청을 보내고, 상대가 확인해야 잠겨요(H).
  m.status = "확인 요청"
  m.noDefects = !items.length
}
export function confirmNoDefects(
  d: DemoState,
  roomId: string,
  kind: Kind,
  role: Role,
) {
  const m = d.rooms.find((r) => r.id === roomId)?.[sessionKey(kind)]
  if (!m || m.author === role || m.status !== "확인 요청" || !m.noDefects)
    throw new Error(
      "상대가 보낸 ‘하자 기록 없음’ 확인 요청에만 답할 수 있어요.",
    )
  m.status = "잠김"
  m.noDefectsConfirmedBy = role
}
// 입주 점검 이름(기존 호출부 호환)
export const moveInStatus = (room: Room, items: Inspection[]) =>
  inspectionStatus(room, items, "in")
export const ensureMoveInAuthor = (
  room: Room,
  role: Role,
  photoOnly: boolean,
) => ensureAuthor(room, "in", role, photoOnly)
export const requestMoveIn = (d: DemoState, roomId: string, role: Role) =>
  requestInspectionAll(d, roomId, "in", role)
// 상대 없음(단독 기록)일 때 작성자가 혼자 점검을 마칩니다(1-1 혼자 할 수 있는 것: 점검 잠금). 상대가 연결되면 확인 요청이 한 번에 가요.
export function finishSoloInspection(
  d: DemoState,
  roomId: string,
  kind: Kind,
  role: Role,
) {
  const room = d.rooms.find((r) => r.id === roomId)!
  if (roomSoloReason(room) !== "상대 없음")
    throw new Error("상대가 없을 때만 혼자 점검을 마칠 수 있어요.")
  const key = sessionKey(kind)
  if (!room[key]) room[key] = newSession(room, kind, role)
  const m = room[key]!
  if (m.author !== role || m.status !== "작성 중")
    throw new Error(`작성 중인 내 ${kindLabel(kind)} 점검만 마칠 수 있어요.`)
  const items = d.inspections.filter(
    (i) =>
      i.roomId === roomId &&
      i.kind === kind &&
      i.author === role &&
      !i.addRequest &&
      !i.removed,
  )
  items.forEach((i) => {
    i.publication = "requested"
    i.solo = true
    i.ack = "확인 대기"
  })
  m.status = "잠김"
  m.soloLocked = true
  m.noDefects = !items.length
  m.requestedAt = nowText()
}

// 목업에서 [혼자 잠그기]를 열 상대 사정(03 H "잠기는 조건", 1-1). 지금 서버가 여는 상대 없음(초대 전)만 열어요
// (초대 거절은 #392·#436 뒤, 상대 탈퇴는 KEEP-4 뒤. 문자를 그만 받은 것만으로는 열지 않음, #392).
// roomSoloReason은 거절도 "상대 없음"으로 보니 연결 상태로 좁혀요. 상대가 연결되면 확인 요청이 다시 가요(requestSoloRecordsOnConnect)
export function canLockAloneMock(room: Room) {
  return room.connection === "연결 전" && roomSoloReason(room) === "상대 없음"
}

// [혼자 잠그기](06 4-7 lock-alone, INSP-1g): 확인 요청 중인 내 입주 점검을 상대 사정으로 혼자 잠가요.
// 항목은 상태 그대로 두고(확인 대기는 "확인 없음"으로 보임) 잠긴 이유는 단독 기록이에요. 응답 요청은 열거나 닫지 않아요.
// 서버의 "기다리는(WAITING) 확인 요청이 없어야 함"은 목업에 응답 요청이 없어 따로 보지 않아요(상대 없음이면 요청이 생기지 않음)
export function lockInspectionAlone(d: DemoState, roomId: string, role: Role) {
  const room = d.rooms.find((r) => r.id === roomId)!
  const m = room.moveIn
  if (!m || m.author !== role || m.status !== "확인 요청")
    throw new Error("확인 요청 중인 내 입주 점검만 혼자 잠글 수 있어요.")
  if (!canLockAloneMock(room))
    throw new Error("아직 상대의 답을 기다리는 중이에요")
  m.status = "잠김"
  m.soloLocked = true
}

// 잠긴 점검에 "하자 기록 없음"을 붙일지(#417 리뷰). 서버 점검이면 lockReason이 NO_ITEMS일 때만이에요:
// 기준 측 항목 없이 상대가 더한 항목만 있어 잠긴 점검은 ALL_RESOLVED라 하자 카드가 있어요(06 4-7 confirm-all, #409).
// 목업은 서버 값이 없어 항목 없이 확인 요청한 점검(noDefects)으로 봐요.
export function lockedWithNoDefects(session?: InspectionSession) {
  if (session?.server) return session.server.lockReason === "NO_ITEMS"
  return Boolean(session?.noDefects)
}

// [혼자 잠그기]로 잠긴 점검(단독 기록, 06 INSP-1g). 서버 점검이면 lockReason SOLO, 목업은 혼자 마친 점검(soloLocked)이에요.
// 상대가 답해 잠긴 점검과 같아 보이지 않게 따로 보여요(08 9장 "언제 잠기나", #465 리뷰)
export function lockedAlone(session?: InspectionSession) {
  if (session?.server) return session.server.lockReason === "SOLO"
  return Boolean(session?.soloLocked)
}

// 잠긴 점검의 머리 꼬리표. 혼자 잠근 점검은 단독 기록(08 9장), 항목 없이 확인으로 잠긴 점검은 "하자 기록 없음".
// 혼자 잠근 쪽이 누구인지는 상세 응답에 없어요(누른 측 = 요청한 측, 06 4-7). 나중에 연결된 상대가 보면 보는 사람의 상대가
// 잠근 사람이라, 머리에는 이름 없이 "상대 확인 없음"으로 쓰고 누가 답하지 않았는지는 항목마다 보여요(lockedAloneAwaiting)
export function lockedText(session: InspectionSession | undefined) {
  if (lockedAlone(session))
    return "점검 완료 · 잠김 · 단독 기록(상대 확인 없음)"
  return lockedWithNoDefects(session)
    ? "점검 완료 · 잠김 · 하자 기록 없음"
    : "점검 완료 · 잠김"
}

// 혼자 잠근 점검에서 답이 없던 항목(확인 대기)은 기다림이 아니라 "(답할 쪽) 확인 없음"으로 보여요(08 8장 예시
// "남은 항목은 확인 없음으로 남아요"). 답할 쪽은 그 항목을 쓰지 않은 쪽이라 보는 사람과 상관없어요. 서버는 항목 상태를 그대로 두고 잠가요(#392).
// 보류·이견은 이미 답이 붙은 것이라 그대로 보여요(06 INSP-1g는 남은 확인 기다림 항목만 말함)
export function lockedAloneAwaiting(
  session: InspectionSession | undefined,
  item: Inspection,
) {
  return lockedAlone(session) && item.ack === "확인 대기"
}

// 기준 측 항목 없이 확인 요청한 점검에서 상대가 더한 항목 중 아직 답이 없는(확인 대기) 것이 있나.
// 있으면 잠금에 두 가지가 모두 필요해요: 기준 측이 아닌 쪽의 "하자 기록 없음" 확인과 그 항목들에 대한 기준 측의 답(03 H "잠기는 조건", #409)
export function counterpartItemsAwaitingAnswer(
  session: InspectionSession | undefined,
  items: Inspection[],
) {
  if (!session?.noDefects || session.status !== "확인 요청") return false
  return lockItems(items).some(
    (i) => i.author !== session.author && i.ack === "확인 대기",
  )
}

// 모두 확인 자리에 어떤 버튼을 둘지(06 4-7 confirm-all). 서버가 confirm-all을 줄 때만 보여요.
// - "하자 기록 없음 확인": 기준 측 항목이 없는 점검에서 기준 측이 아닌 쪽만(기준 측은 NOT_COUNTERPART_SIDE)
// - "남은 항목 모두 확인": 답할 항목이 있는 쪽. 기준 측 항목이 없어도 기준 측은 상대가 더한 항목에 답해요(#409)
export function confirmAllButtons(
  session: InspectionSession | undefined,
  mine: boolean,
  canConfirmAll: boolean,
) {
  const noDefects = Boolean(session?.noDefects)
  return {
    noDefects: canConfirmAll && noDefects && !mine,
    items: canConfirmAll && (!noDefects || mine),
  }
}
