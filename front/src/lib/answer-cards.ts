import { sideName, withSubject } from "@/lib/words"
import type {
  Answer,
  AnswerCard,
  AnswerChoice,
  SendResult,
} from "@/api/answers"

// 확인할 일 줄에 붙일 기록 이름(UX 후보 2). 홈 목록(GET /api/me/home toAnswer)에는 대상 제목이 없어서,
// 이미 받아 둔 수리 건(홈 받기가 호실마다 수리 건 목록을 받아요)에서 찾아요. 새 요청을 하지 않고, 못 찾으면 이름 없이 종류만 보여요.
// 대상이 수리 건이면 그 건, 진행 기록·지불처럼 수리 건에 속하면 그 부모 수리 건이에요
export function answerRecordName(
  card: Pick<AnswerCard, "targetKind" | "targetId" | "recordId">,
  repairs: readonly { id: string; title: string }[],
): string | undefined {
  const repairId =
    card.targetKind === "REPAIR_CASE" ? card.targetId : card.recordId
  if (!repairId) return undefined
  return repairs.find((r) => r.id === repairId)?.title || undefined
}

// 확인 카드 화면 도우미(03 1-4 "확인 카드", 08 12장): 두 칸 나누기, 넘기는 순서, 화면 말, 요약, 남은 시간

// 사유가 꼭 필요한 답(이견·보류, 아직 안 됐어요·끝내기 반대·거주 종료 거절)
export const needsReason = (answer: Answer) => answer !== "ACK"

// 화면 말(06 부록 A): 종류마다 맞아요·더 필요해요·이견을 다르게 불러요
export function answerLabel(card: AnswerCard, answer: Answer): string {
  switch (card.kind) {
    case "PROPOSAL":
      return answer === "ACK" ? "동의" : "아니에요 · 다른 안"
    case "CLOSE_CONFIRM":
      return answer === "ACK" ? "끝났어요" : "아직 안 됐어요"
    case "SETTLE_FINISH":
      return answer === "ACK" ? "끝내기 확인" : "아직 안 끝났어요"
    case "END_REQUEST":
      return answer === "ACK" ? "이사했어요" : "아직 살아요"
    default:
      return answer === "ACK"
        ? "맞아요"
        : answer === "NEED_MORE"
          ? "더 필요해요"
          : "이견"
  }
}

// 두 칸(03 1-4 "두 칸"): 먼저 보면 좋아요 / 정산 전까지 보면 돼요. 칸 안은 요청이 열린 순서예요.
// 같은 시각이면 서버 홈 순서(06 4-2: 종류 이름 → 대상 ID)를 따라요. 요청 ID는 UUID라 순서 뜻이 없어 마지막에만 써요(#756)
const byText = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0)
export function splitColumns(cards: readonly AnswerCard[]) {
  const ordered = [...cards].sort(
    (a, b) =>
      Date.parse(a.openedAt) - Date.parse(b.openedAt) ||
      byText(a.kind, b.kind) ||
      byText(a.targetId, b.targetId) ||
      byText(a.requestId, b.requestId),
  )
  return {
    first: ordered.filter((c) => c.first),
    later: ordered.filter((c) => !c.first),
  }
}

// 한 건씩 넘기는 순서: "먼저" 칸부터, 칸 안은 열린 순서(08 12장 "1/12")
export function cardOrder(cards: readonly AnswerCard[]) {
  const { first, later } = splitColumns(cards)
  return [...first, ...later]
}

// 요약 "맞아요 9 · 더 필요해요 2 · 이견 1"(03 1-4 "마지막 요약")
export function summaryCounts(choices: readonly AnswerChoice[]) {
  const count = (a: Answer) => choices.filter((c) => c.answer === a).length
  return {
    ack: count("ACK"),
    needMore: count("NEED_MORE"),
    dispute: count("DISPUTE"),
  }
}

const HOUR = 36e5
// "14시간 안에 답하지 않으면 서윤 님이 혼자 진행할 수 있어요"의 남은 시간. 지났으면 undefined
export function hoursLeft(dueAt: string | undefined, now = Date.now()) {
  if (!dueAt) return undefined
  const ms = Date.parse(dueAt) - now
  if (Number.isNaN(ms) || ms <= 0) return undefined
  return Math.max(1, Math.floor(ms / HOUR))
}

// 보내지 못한 이유를 카드에 보일 말로(03 1-4 "그사이 바뀐 건만 '내용이 바뀌어 보내지 못했어요'")
export function failureText(r: Extract<SendResult, { ok: false }>) {
  return r.code === "VERSION_CONFLICT" || r.code === "NOT_CURRENT_PROPOSAL"
    ? "내용이 바뀌어 보내지 못했어요"
    : r.message
}

// "14시간 안에 답하지 않으면 집주인이 혼자 진행할 수 있어요"(03 1-4 "남은 시간"은 "먼저" 칸에만)
export function firstText(card: AnswerCard, now = Date.now()) {
  const left = hoursLeft(card.dueAt, now)
  const who = card.soloBy ? withSubject(sideName(card.soloBy)) : "상대가"
  return left
    ? `${left}시간 안에 답하지 않으면 ${who} 혼자 진행할 수 있어요`
    : `답하지 않으면 ${who} 혼자 진행할 수 있어요`
}

// [기록 화면에서 고르기]로 갈 곳(#510). 그 요청에 답하는 기존 화면으로만 보내요(새 답 화면을 만들지 않음)
//  - 수리 건: 하자·종료 확인·진행 상황, 수리 건 고친 내용, 수리비 부담 제안 → 수리 상세
//  - 진행 기록·지불(서버가 준 상위 수리 건): 바뀐 상황 확인, 금액 확인, 지불 고친 내용 → 그 수리 상세
//  - 점검·점검 항목 → 점검 / 정산·정산 항목, 송금의 받은 돈 확인·고친 내용 → 퇴거·정산 / 거주 종료 요청 → 그 호실 홈(거주 종료 카드)
//  - 그 밖(입주일처럼 답할 화면이 아직 없는 것) → 경과
// 화면 위치만 정해요. 그 화면의 답 버튼은 각 API의 HTTP 연결(connected.ts)이 열려야 보여요
// 서버 대상 종류가 없는 목업 카드는 요청 종류로 정해요
export type RecordRoute =
  | { page: "detail"; repairId: string }
  | { page: "inspection" | "checkout" | "home" | "timeline" }
export function recordRoute(card: AnswerCard): RecordRoute {
  if (card.recordId) return { page: "detail", repairId: card.recordId }
  const t = card.targetKind
  if (t === undefined) {
    if (
      card.kind === "DEFECT_CONFIRM" ||
      card.kind === "CLOSE_CONFIRM" ||
      card.kind === "PROGRESS_CHECK"
    )
      return { page: "detail", repairId: card.targetId }
    if (card.kind === "INSPECTION_CONFIRM") return { page: "inspection" }
    return { page: "timeline" }
  }
  if (t === "REPAIR_CASE") return { page: "detail", repairId: card.targetId }
  if (t === "INSPECTION" || t === "INSPECTION_ITEM")
    return { page: "inspection" }
  if (t === "SETTLEMENT" || t === "SETTLEMENT_ITEM") return { page: "checkout" }
  // 송금은 받은 돈 확인과 고친 내용 모두 정산 화면의 송금 카드에서 답해요(고친 내용 버튼은 서버 availableActions, #738)
  if (
    t === "SETTLEMENT_TRANSFER" &&
    (card.kind === "RECEIPT_CONFIRM" || card.kind === "CORRECTION_CONFIRM")
  )
    return { page: "checkout" }
  if (card.kind === "END_REQUEST") return { page: "home" }
  return { page: "timeline" }
}
