import { sideName, withSubject } from "@/lib/words"
import type {
  Answer,
  AnswerCard,
  AnswerChoice,
  SendResult,
} from "@/api/answers"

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

// 두 칸(03 1-4 "두 칸"): 먼저 보면 좋아요 / 정산 전까지 보면 돼요. 칸 안은 요청이 열린 순서예요
export function splitColumns(cards: readonly AnswerCard[]) {
  const ordered = [...cards].sort(
    (a, b) =>
      Date.parse(a.openedAt) - Date.parse(b.openedAt) ||
      (a.requestId < b.requestId ? -1 : 1),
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
