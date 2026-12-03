import type { InspectionAction, RoomAction } from "./actions"
import type { AvailableActionsApi, Viewer } from "./available-actions"

// HTTP: availableActions는 서버가 상세 조회 응답에 담아 줘요(06 4-0). 화면은 계산하지 않고 꺼내기만 해요.
// 응답 본문 형식이 정해지면 http-records의 변환 함수가 기록마다 availableActions를 붙여 두고, 여기서는 그 값을 읽어요.
const blocked = (v?: Viewer) => Boolean(v?.guest || v?.readOnly)
const fromServer = <T>(record: unknown, v?: Viewer): T[] => {
  if (blocked(v)) return []
  const list = (record as { availableActions?: unknown } | null)
    ?.availableActions
  return Array.isArray(list) ? (list as T[]) : []
}

// 정산 완료(읽기 전용)에도 서버가 주면 그대로 보이는 공유 행동(06 4-3 resume-sharing "정산 완료 뒤에도 보관 기간 안이면 됨",
// CONS-3i, 03 6-2 다시 동의). 서버가 같은 판단으로 줄 때만 있어서 화면에서 다시 거르지 않아요(F-15)
const SHARING_ACTIONS: ReadonlySet<string> = new Set([
  "stop-sharing",
  "resume-sharing",
  "reconsent-sharing",
])

export const httpAvailableActions: AvailableActionsApi = {
  // 호실은 상세(GET /api/rooms/{id})의 값을 room.server에 둬요(http-rooms).
  // 읽기 전용이면 공유 행동만 남겨요. 손님(guest)에게는 아무것도 주지 않아요
  room: (room, _role, v) =>
    v?.readOnly && !v.guest
      ? fromServer<RoomAction>(room.server).filter((a) =>
          SHARING_ACTIONS.has(a),
        )
      : fromServer(room.server, v),
  // 점검은 상세(GET /api/inspections/{id})의 값을 room.moveIn·moveOut.server에 둬요(http-inspection-view, #660).
  // 점검이 아직 없으면 호실 상세의 inspections(입주 점검 시작)·move-out-inspections(퇴거 점검 시작, 06 4-3)가 시작 버튼이에요
  inspection: (_db, room, kind, _role, v) => {
    if (blocked(v)) return []
    const session = kind === "in" ? room.moveIn : room.moveOut
    if (session) return fromServer<InspectionAction>(session.server, v)
    const start = kind === "in" ? "inspections" : "move-out-inspections"
    return fromServer<string>(room.server, v).includes(start) ? ["start"] : []
  },
  inspectionItem: (item, _role, v) => fromServer(item.server, v),
  // 정산은 호실의 정산(GET /api/rooms/{id}/settlement)의 값을 room.settlement에 둬요(http-settlement-view, #442)
  settlement: (room, _role, v) => fromServer(room.settlement, v),
  settlementItem: (item, _role, v) => fromServer(item, v),
  // 송금은 정산 상세의 송금마다 준 값을 transfer.server에 둬요(http-settlement-view)
  transfer: (t, _role, v) => fromServer(t.server, v),
  payment: (p, _role, v) => fromServer(p, v),
  correction: (c, _role, _list, v) => fromServer(c, v),
}
