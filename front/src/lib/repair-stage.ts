import type { Repair, Role } from "@/data/demo"
import { moneyLabel } from "@/lib/activity"
import { hasUnsettledMoney } from "@/lib/service-rules"
import type { StatusTone } from "@/lib/plain-words"
import { myTurn, theirWaits } from "@/lib/turn"

// 목록에서 수리 건 하나를 한 단계 말로 보여요. 하자 확인·수리·수리비 세 줄은 상세(08 1장)에서 따로 보이고,
// 목록은 "지금 어디까지 왔나"만 보여 줘요. 서버 상태는 바꾸지 않고 화면 말만 정해요.
export interface RepairStage {
  text: string
  tone: StatusTone
}

export const moneySettled = (r: Repair) =>
  moneyLabel(r) === "합의됨" || moneyLabel(r) === "비용 없음"

// alone: 상대가 아직 없으면 "확인 기다리는 중" 대신 "고치기 전"(기다릴 상대가 없어요)
export function repairStage(r: Repair, alone = false): RepairStage {
  // 끝남은 홈 돈 카드·돈 탭과 같은 기준(hasUnsettledMoney, 03 E "완전히 끝남"): 합의했어도 낸 돈이 몫과 다르면 남은 건이에요
  if (r.status === "처리 완료")
    return hasUnsettledMoney(r)
      ? { text: "고침 · 수리비 정리 남음", tone: "wait" }
      : { text: "끝남", tone: "done" }
  if (r.closeBy) return { text: "다 고쳤는지 확인 중", tone: "progress" }
  if (r.status === "처리 중") return { text: "고치는 중", tone: "progress" }
  // 아직 고치기 전: 하자를 어디까지 이야기했는지로 나눠요
  if (r.ack === "확인됨" || (alone && r.ack === "확인 대기"))
    return { text: "고치기 전", tone: "progress" }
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

export function repairGroup(r: Repair, role: Role): RepairGroup {
  if (nextForMe(r, role)) return "mine"
  if (theirWaits(r, role).length) return "theirs"
  if (repairStage(r).tone === "done") return "done"
  // 상대가 하자에 아직 답하지 않았거나(내가 등록), 내가 보충을 요청해 둔 건은 기다리는 중이에요.
  // 이견은 누구의 차례도 아니라 진행 중으로 둬요
  const open = r.status !== "처리 완료"
  const waitingOnThem =
    open &&
    ((r.ack === "확인 대기" && r.author === role) ||
      (r.ack === "보충 요청" && r.author !== role))
  return waitingOnThem ? "theirs" : "progress"
}
