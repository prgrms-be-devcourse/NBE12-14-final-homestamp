import type { RoomAction } from "@/api/actions"
import type { Role, Room } from "@/data/demo"
import { canChangeInvitePhone } from "@/lib/workflows"

// 서버가 연결되기 전 Mock: GET /api/rooms/{id}의 availableActions를 서버 대신 계산해요.
// 서버가 연결되면 응답에 담긴 값을 그대로 쓰고 이 함수는 쓰지 않아요.
export function roomAvailableActions(
  room: Room,
  role: Role,
  viewer: { guest?: boolean; readOnly?: boolean } = {},
): RoomAction[] {
  if (viewer.guest || viewer.readOnly) return []
  const living = room.status === "거주 중"
  const out: RoomAction[] = []
  const add = (a: RoomAction, when: boolean) => {
    if (when) out.push(a)
  }
  // 초대(invite)는 연결 전 자리만, 초대됨·거절됨 자리는 번호 고쳐 다시 초대(counterpart-phone)예요(06 4-3, 서버와 같은 나눔)
  add("invite", room.connection === "연결 전" && room.creator === role)
  add("counterpart-phone", canChangeInvitePhone(room, role))
  // 부위 바꾸기(ROOM-3, #456): 정산 완료·합류 전 기록(위 readOnly)만 막고 거주 종료 뒤에도 돼요.
  // 공유를 그만둔 사람은 서버가 빼요(목업에는 그 상태가 없음)
  add("parts", true)
  add("repair-cases", living)
  // 거주 종료(ROOM-9): 세입자 쪽은 바로, 집주인 쪽은 요청(이미 요청했으면 답을 기다려요)
  add("move-out", living && !(role === "임대인" && room.endRequested))
  add(
    "move-out-confirm",
    living && Boolean(room.endRequested) && role === "임차인",
  )
  add(
    "move-out-reject",
    living && Boolean(room.endRequested) && role === "임차인",
  )
  // 미확인 뒤 적용은 버튼이 아니라 서버 작업자 몫이에요(03 A "이사함 기록", #370 A-10)
  return out
}
