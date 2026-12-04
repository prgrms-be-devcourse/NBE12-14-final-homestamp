import type { Role, Room } from "@/data/demo"

// S-06 거주 종료 카드(06 S-06 표, ROOM-9)에 보일 것. 버튼은 이 값이 아니라 서버 availableActions로만 정해요(06 4-0).
// 서버가 연결되면 호실 상세(GET /api/rooms/{id})의 endRequest·endedAt·endSoloReason으로, 그 전에는 목업 칸으로 만들어요.
export type RoomEndView =
  | { kind: "none" }
  // 세입자 쪽: 집주인이 이사했다고 남겼어요(요청을 연 날짜, 남은 시간은 dueAt이 있을 때만)
  | { kind: "asked"; openedAt?: string; dueAt?: string | null }
  // 집주인 쪽: 세입자의 답을 기다려요(N일째)
  | { kind: "waiting"; openedAt?: string; unconfirmed: boolean }
  // 세입자가 "아직 살고 있어요"로 답함(양쪽, 그 뒤 집주인은 다시 요청할 수 있어요)
  | { kind: "still-living"; reason?: string | null }
  // 거주 종료됨(양쪽, 공유를 그만둔 뒤에도 보여요)
  | {
      kind: "ended"
      endedAt?: string | null
      soloReason?: string | null
      // 정산 자동 마감 예정 시각(서버 값 그대로, 정산 완료면 없음)
      autocloseDueAt?: string | null
    }

const OPEN = new Set(["WAITING", "UNCONFIRMED"])

export function roomEndView(room: Room, role: Role): RoomEndView {
  const server = room.server
  if (server?.availableActions) {
    // 거주 종료 사실과 날짜는 정산 완료 뒤에도 양쪽에 보여요(03 B, 불변식 18의 예외)
    if (room.status !== "거주 중")
      return {
        kind: "ended",
        endedAt: server.endedAt,
        soloReason: server.endSoloReason,
        autocloseDueAt: autocloseDueOf(room),
      }
    const req = server.endRequest
    if (req && OPEN.has(req.status))
      return server.mySide === "TENANT"
        ? { kind: "asked", openedAt: req.openedAt, dueAt: req.dueAt }
        : {
            kind: "waiting",
            openedAt: req.openedAt,
            unconfirmed: req.status === "UNCONFIRMED",
          }
    if (req?.status === "ANSWERED" && req.rejectReason)
      return { kind: "still-living", reason: req.rejectReason }
    return { kind: "none" }
  }
  // 목업
  if (room.status !== "거주 중") return { kind: "ended" }
  if (room.status !== "거주 중" || !room.endRequested) return { kind: "none" }
  return role === "임차인"
    ? { kind: "asked" }
    : { kind: "waiting", unconfirmed: room.endWait === "미확인" }
}

// 거주 종료 창의 결과 안내(UX 후보 3). 버튼·상태 전이는 그대로이고 결과만 알려요(03 4장 이사함 기록, 06 ROOM-9).
// 집주인 측 요청은 세입자 답으로 바뀌어요. 답이 없을 때의 적용(미확인)은 기다림·전달 조건이 붙어 여기서 약속하지 않아요
export function moveOutHint(
  role: Role,
  endsNow: boolean,
  buttons: { moveOut: boolean; confirm: boolean },
): string | undefined {
  const after = "거주 종료 뒤에는 퇴거 점검과 정산을 할 수 있어요."
  if (role === "임차인") {
    const names = [
      buttons.confirm && "[맞아요]",
      buttons.moveOut && "[이사했어요]",
    ]
      .filter(Boolean)
      .join("나 ")
    return names ? `${names}를 누르면 바로 거주 종료돼요. ${after}` : undefined
  }
  if (!buttons.moveOut) return undefined
  return endsNow
    ? `답할 세입자가 없어 [이사함]을 누르면 바로 거주 종료돼요. ${after}`
    : "[이사함]을 누르면 바로 끝나지 않고 세입자에게 거주 종료 확인 요청이 가요. 세입자가 [맞아요]로 답하면 거주 종료되고, [아직 살고 있어요]로 답하면 거주 중 그대로예요."
}

// [이사했어요]·[이사함]이 바로 거주 종료가 되나(그러면 확인 창을 먼저 띄워요). 세입자 측은 늘 바로예요.
// 집주인 측은 세입자가 답할 수 있는 자리(연결됨·공유 중단)면 거주 종료 요청이고, 아니면 바로 거주 종료예요.
// 서버는 집주인에게 move-out을 이 두 경우에만 주므로(요청은 답할 세입자가 있을 때, 바로 종료는 물을 세입자가 없을 때,
// RoomTransitions) 화면이 세입자 자리 목록을 따로 고르지 않아요. #428·초대 거절 합의로 바로 종료되는 자리가 늘어도 그대로예요
const ANSWERING = new Set(["CONNECTED", "SHARING_STOPPED"])
export function moveOutEndsNow(room: Room, role: Role): boolean {
  if (role === "임차인") return true
  if (room.server) return !ANSWERING.has(room.server.counterpartStatus)
  return room.connection === "연결 전"
}

// "○월 ○일"(한국 날짜)
export const monthDay = (iso: string) => {
  const parts = new Intl.DateTimeFormat("ko-KR", {
    timeZone: "Asia/Seoul",
    month: "numeric",
    day: "numeric",
  }).formatToParts(new Date(iso))
  const get = (t: string) => parts.find((p) => p.type === t)?.value
  return `${get("month")}월 ${get("day")}일`
}

// 연 날을 1일째로 세요(한국 날짜 기준)
export const dayCount = (iso: string, now: Date = new Date()) => {
  const day = (d: Date) =>
    Date.parse(d.toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" }))
  return Math.max(
    1,
    Math.round((day(now) - day(new Date(iso))) / 86_400_000) + 1,
  )
}

// 남은 시간(기한이 지났으면 null). 기한이 없으면 보이지 않아요(NOTI-4b)
export const timeLeft = (dueAt: string, now: Date = new Date()) => {
  const ms = Date.parse(dueAt) - now.getTime()
  if (ms <= 0) return null
  const hours = Math.ceil(ms / 3_600_000)
  return hours >= 24
    ? `${Math.floor(hours / 24)}일 ${hours % 24}시간 남음`
    : `${hours}시간 남음`
}

// 혼자 남긴 거주 종료의 이유(MOVE_OUT payload solo_reason) 문구. 모르는 값은 이유를 붙이지 않아요
const SOLO_TEXT: Record<string, string> = {
  NO_COUNTERPART: "세입자 없이 남긴 거주 종료",
  NOT_CONNECTED: "세입자가 아직 연결하지 않았어요",
  // 세입자가 탈퇴한 뒤 집주인이 혼자 남긴 거주 종료(03 6-4 혼자 진행 ③, 08 "탈퇴했어요")
  COUNTERPART_WITHDRAWN: "세입자가 탈퇴했어요",
  // 거주 종료 요청에 세입자 답이 없어 미확인 뒤 적용된 거주 종료(ROOM-9d, 06 GET /api/rooms/{id} endSoloReason, #370 A-10)
  UNCONFIRMED: "세입자 확인 없이 적용",
}
export const endSoloText = (reason?: string | null) =>
  reason ? SOLO_TEXT[reason] : undefined

// 정산 자동 마감 예정 시각(06 4-3 autocloseDueAt, KEEP-2, #537). 거주 종료(정산 완료 전)이고 서버가 준 값이 있을 때만 있어요.
// 기한이 지났어도 아직 마감 전(작업자가 돌기 전)이면 서버 값을 그대로 보여요. 거주 종료일에 90일을 더하는 식으로 계산하지 않아요
export function autocloseDueOf(room: Room): string | undefined {
  if (room.status !== "거주 종료") return undefined
  return room.server?.autocloseDueAt ?? undefined
}

// 기한 전: "○월 ○일에 정산이 지금 상태 그대로 마감돼요"(08 S-06 거주 종료 안내·예고와 같은 말).
// 기한이 지났는데 아직 거주 종료: "자동 마감 예정일(○월 ○일)이 지났어요. 아직 마감되지 않았어요"(08 부록, #819 A).
// 지금 시각과 비교는 문구를 고르는 데만 써요. 마감됐는지는 서버 상태(정산 완료)가 정하고, 작업자가 꺼져 있거나 늦을 수 있어
// 곧 마감된다고 말하지 않아요. 경계는 작업자와 같아요(기한 <= 지금이면 마감 대상, AutocloseWorker)
export const autocloseText = (dueAt: string, now: Date = new Date()) =>
  Date.parse(dueAt) <= now.getTime()
    ? `자동 마감 예정일(${monthDay(dueAt)})이 지났어요. 아직 마감되지 않았어요`
    : `${monthDay(dueAt)}에 정산이 지금 상태 그대로 마감돼요`
