import type { Event, Repair, Role } from "@/data/demo"

// 수리 건에 지금 걸려 있는 상대의 사유(06 S-12 "상태·사유를 한 자리에"). 서버 경과(행동 순서)로만 찾아요.
// 시각을 비교하지 않고 "이 건의 같은 갈래 행동 중 마지막이 무엇인지"로 정해요:
// - 하자: 하자 인정이 보충 요청·이견이고, 이 건의 하자 응답·보충 중 마지막이 그 답(NEED_MORE·DISPUTE)이면 그 사유.
//   그 뒤 보충하고 다시 요청했으면 지난 사유라 보이지 않아요
// - 수리: 처리 중이고, 이 건의 종료 요청·아직 안 됐어요·종료 확인·혼자 종료 중 마지막이 아직 안 됐어요면 그 사유.
//   다시 종료를 요청했거나 끝났으면 보이지 않아요. 혼자 종료 뒤 이견(closeObjection, REP-5f)은 따로예요
// 서버가 보는 사람 기준으로 거른 경과라 공유를 그만둔 뒤 보이지 않는 행동은 여기에도 없어요. 목업 경과(action 없음)는 아무것도 찾지 않아요
export interface CurrentReason {
  by: Role
  reason: string
  at: string
}

const DEFECT_TYPES = new Set(["RESPOND_DEFECT", "SUPPLEMENT"])
const CLOSE_TYPES = new Set([
  "REQUEST_CLOSE",
  "NOT_YET",
  "CONFIRM_CLOSE",
  "CLOSE_ALONE",
])
const DEFECT_ANSWER: Partial<Record<Repair["ack"], string>> = {
  "보충 요청": "NEED_MORE",
  이견: "DISPUTE",
}

const ofCase = (events: readonly Event[], id: string) =>
  events.filter(
    (e) =>
      e.action &&
      (e.target?.id === id ||
        (e.ref?.kind === "REPAIR_CASE" && e.ref.id === id)),
  )

const lastOf = (events: readonly Event[], types: ReadonlySet<string>) =>
  events.filter((e) => types.has(e.action!.type)).at(-1)

const asReason = (e: Event | undefined): CurrentReason | undefined =>
  e?.action?.reason && (e.by === "임차인" || e.by === "임대인")
    ? { by: e.by, reason: e.action.reason, at: e.at }
    : undefined

export function currentReasons(
  r: Pick<Repair, "id" | "ack" | "status" | "closeBy">,
  events: readonly Event[],
): { defect?: CurrentReason; notYet?: CurrentReason } {
  const mine = ofCase(events, r.id)
  const answer = DEFECT_ANSWER[r.ack]
  const lastDefect = answer ? lastOf(mine, DEFECT_TYPES) : undefined
  const defect =
    lastDefect?.action?.type === "RESPOND_DEFECT" &&
    lastDefect.action.answer === answer
      ? asReason(lastDefect)
      : undefined
  const lastClose =
    r.status === "처리 중" && !r.closeBy ? lastOf(mine, CLOSE_TYPES) : undefined
  const notYet =
    lastClose?.action?.type === "NOT_YET" ? asReason(lastClose) : undefined
  return { ...(defect ? { defect } : {}), ...(notYet ? { notYet } : {}) }
}
