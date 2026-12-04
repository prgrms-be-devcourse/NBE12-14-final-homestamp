import type { RoomMoneyLeft } from "@/api/home-money"
import type { Repair, Role } from "@/data/demo"
import { moneyLabel } from "@/lib/activity"
import { hasUnsettledMoney } from "@/lib/service-rules"
import { REPAIR_NOT_STARTED, type StatusTone } from "@/lib/plain-words"
import { myTurn, theirWaits } from "@/lib/turn"

// 목록에서 수리 건 하나를 한 단계 말로 보여요. 하자 확인·수리·수리비 세 줄은 상세(08 1장)에서 따로 보이고,
// 목록은 "지금 어디까지 왔나"만 보여 줘요. 서버 상태는 바꾸지 않고 화면 말만 정해요.
export interface RepairStage {
  text: string
  tone: StatusTone
}

export const moneySettled = (r: Repair) =>
  moneyLabel(r) === "합의됨" || moneyLabel(r) === "비용 없음"

// 처리 완료 건의 돈을 서버 판단(GET /api/me/home moneyLeft, 06 4-2·MONEY-5)으로 볼 때 넘기는 값(#778).
// 넘기지 않으면(목업·서버에 없는 판·합류 전 기록) 지금처럼 화면 계산(hasUnsettledMoney)을 써요
export type ServerMoneyView =
  // 서버가 이 호실을 판단해 줬어요. 처리 완료 건이 목록에 없으면 남은 돈이 없어요(#778 C 7332781665)
  // stale이면 다시 읽는 중·다시 읽다 실패라 목록에 없는 건을 끝남으로 보지 않아요
  | { status: "ready"; repairIds: ReadonlySet<string>; stale?: boolean }
  // 읽는 중·읽기 실패: "끝남"이라고 단정하지 않고 "고침"까지만
  | { status: "pending" }
  // 정산 완료 호실: 서버 판단 범위 밖이고 돈은 정산으로 끝났어요
  | { status: "settled" }

const MONEY_LEFT: RepairStage = {
  text: "고침 · 수리비 정리 남음",
  tone: "wait",
}
const DONE: RepairStage = { text: "끝남", tone: "done" }

function doneStage(r: Repair, money?: ServerMoneyView): RepairStage {
  if (!money) return hasUnsettledMoney(r) ? MONEY_LEFT : DONE
  if (money.status === "settled") return DONE
  if (money.status === "pending") return { text: "고침", tone: "progress" }
  if (money.repairIds.has(r.id)) return MONEY_LEFT
  return money.stale ? { text: "고침", tone: "progress" } : DONE
}

// 호실의 moneyLeft 읽기 상태로 목록 카드에 넘길 값을 정해요(#778, C 7332781665). 정산 완료 호실은 끝남,
// 합류 전 기록과 moneyLeft가 없는 판(목업·서버에 없음·읽지 않음)은 화면 계산(undefined), 읽는 중·처음 실패는 pending이에요
export function serverMoneyView(
  state: RoomMoneyLeft,
  room: { settled: boolean; preJoin: boolean },
): ServerMoneyView | undefined {
  if (room.settled) return { status: "settled" }
  if (room.preJoin || state.status === "unavailable") return undefined
  if (state.status !== "ready") return { status: "pending" }
  return {
    status: "ready",
    repairIds: new Set(state.lines.map((m) => m.repairCaseId)),
    stale: state.stale,
  }
}

// alone: 상대가 아직 없으면 "확인 기다리는 중" 대신 "수리 시작 전"(기다릴 상대가 없어요)
export function repairStage(
  r: Repair,
  alone = false,
  money?: ServerMoneyView,
): RepairStage {
  // 끝남은 홈 돈 카드·돈 탭과 같은 기준(03 E "완전히 끝남"): 합의했어도 낸 돈이 몫과 다르면 남은 건이에요.
  // 서버 판단을 받았으면 그것을, 아니면 화면 계산(hasUnsettledMoney)을 써요(#778)
  if (r.status === "처리 완료") return doneStage(r, money)
  if (r.closeBy) return { text: "다 고쳤는지 확인 중", tone: "progress" }
  if (r.status === "처리 중") return { text: "고치는 중", tone: "progress" }
  // 아직 고치기 전: 하자를 어디까지 이야기했는지로 나눠요
  if (r.ack === "확인됨" || (alone && r.ack === "확인 대기"))
    return { text: REPAIR_NOT_STARTED, tone: "progress" }
  if (r.ack === "보충 요청")
    return { text: "사진·설명이 더 필요해요", tone: "wait" }
  if (r.ack === "이견") return { text: "서로 기억이 달라요", tone: "wait" }
  if (r.ack === "상대 미확인")
    return { text: "확인 없이 지났어요", tone: "wait" }
  return { text: "확인 기다리는 중", tone: "wait" }
}

// 등록한 쪽이 보충 요청을 받았으면 보충은 내 할 일이에요(서버 availableActions의 supplement와 같은 때)
export function nextForMe(r: Repair, role: Role): string | undefined {
  const turn = myTurn(r, role)
  if (turn) return turn
  if (r.status !== "처리 완료" && r.author === role && r.ack === "보충 요청")
    return "사진·설명 보충"
  return undefined
}

export type RepairGroup = "mine" | "theirs" | "progress" | "done"
export const REPAIR_GROUP_TITLE: Record<RepairGroup, string> = {
  mine: "내가 할 일",
  theirs: "상대 답 기다리는 중",
  progress: "진행 중",
  done: "끝난 수리",
}

export function repairGroup(
  r: Repair,
  role: Role,
  money?: ServerMoneyView,
): RepairGroup {
  if (nextForMe(r, role)) return "mine"
  if (theirWaits(r, role).length) return "theirs"
  if (repairStage(r, false, money).tone === "done") return "done"
  // 상대가 하자에 아직 답하지 않았거나(내가 등록), 내가 보충을 요청해 둔 건은 기다리는 중이에요.
  // 이견은 누구의 차례도 아니라 진행 중으로 둬요
  const open = r.status !== "처리 완료"
  const waitingOnThem =
    open &&
    ((r.ack === "확인 대기" && r.author === role) ||
      (r.ack === "보충 요청" && r.author !== role))
  return waitingOnThem ? "theirs" : "progress"
}
