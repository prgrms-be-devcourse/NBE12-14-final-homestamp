import type {
  NoticeLine,
  SentRequestBody,
  SentRequestStep,
} from "@/api/sent-requests"
import { timeLeft } from "@/lib/room-end"

// 보낸 쪽 통지 상태 한 줄의 화면 말(06 NOTI-4a·4b, 03 K "보낸 사람에게", #536).
// "발송 성공"·"다시 보냈어요"라는 말은 쓰지 않아요(받았다는 오해). 문자를 껐는지 수신 거부인지도 말하지 않아요.
export const LINE_TEXT: Record<NoticeLine, string> = {
  SOON: "곧 보낼게요",
  LATER: "내일 아침에 보낼게요",
  SENT: "보냈어요 · 받았는지 확인 중",
  DELIVERED: "받았어요",
  VIEWED: "열어 봤어요",
  FAILED: "문자가 가지 않았어요",
  IN_APP: "서비스 안 알림으로 알렸어요",
}

// 줄을 보이는 요청 상태: 기다림·미확인만. 닫힌 요청의 대기 문자는 보내기 직전에 취소되므로 그 사이의 "곧 보낼게요"를 숨겨요(#685)
const OPEN = new Set<SentRequestBody["status"]>(["WAITING", "UNCONFIRMED"])

// 이 기록·요청 종류에서 보일 요청 한 건. 같은 대상에 여럿이면 열린 것 중 가장 최근 것(서버가 연 순서로 줌, #538 답).
// 열린 것이 없거나 통지가 없으면(line null) 줄을 보이지 않아요
export function sentFor(
  list: readonly SentRequestBody[],
  kind: string,
  target: { kind: string; id: string },
): SentRequestBody | undefined {
  const open = list.filter(
    (s) =>
      s.kind === kind &&
      s.target.kind === target.kind &&
      s.target.id === target.id &&
      OPEN.has(s.status),
  )
  const last = open[open.length - 1]
  return last?.line ? last : undefined
}

export function lineText(s: Pick<SentRequestBody, "line" | "renotified">) {
  if (!s.line) return ""
  const text = LINE_TEXT[s.line]
  return s.renotified ? `다시 알렸어요 · ${text}` : text
}

// 남은 시간(NOTI-4b). 보냈지만 받았는지 모를 때는 시간을 세지 않아요. 기다림이 시작된 뒤(remainingUntil)만 보이고,
// 추정 기한이면 "약"을 붙여요. 미확인이 된 요청이나 지난 기한은 보이지 않아요(미확인은 요청 상태로만)
export function remainingText(
  s: Pick<
    SentRequestBody,
    "line" | "status" | "remainingUntil" | "remainingEstimated"
  >,
  now: Date = new Date(),
) {
  if (s.line === "SENT") return "받으면 그때부터 72시간을 세요"
  if (s.status !== "WAITING" || !s.remainingUntil) return undefined
  const left = timeLeft(s.remainingUntil, now)
  if (!left) return undefined
  return s.remainingEstimated ? `약 ${left}` : left
}

const STEP_KIND: Record<string, string> = {
  REQUEST: "확인 요청",
  RENOTIFY: "다시 알림",
  INVITE: "초대",
  SETTLEMENT_INVITE: "정산 초대",
  INFO: "안내",
}
const CHANNEL: Record<string, string> = {
  SMS: "문자",
  IN_APP: "서비스 안 알림",
}
// 이력 한 칸의 시각들. 저장된 시각이 없으면 그 칸은 비워요(시각을 만들어 내지 않음)
const TIMES = [
  ["requestedAt", "보낼 준비"],
  ["sentAt", "보냄"],
  ["deliveredAt", "받음"],
  ["viewedAt", "열어 봄"],
  ["failedAt", "가지 않음"],
] as const satisfies readonly (readonly [keyof SentRequestStep, string])[]

export interface HistoryRow {
  title: string
  times: { label: string; at: string }[]
}

// 알림 이력([알림 이력 ▸]). 보내기 전에 취소된 통지는 건너뛰어요(#685·#707)
export function historyRows(steps: readonly SentRequestStep[]): HistoryRow[] {
  return steps
    .filter((s) => s.status !== "CANCELLED")
    .map((s) => ({
      title: `${CHANNEL[s.channel] ?? "알림"} · ${STEP_KIND[s.kind] ?? "알림"}`,
      times: TIMES.flatMap(([key, label]) => {
        const at = s[key]
        return at ? [{ label, at }] : []
      }),
    }))
}

// 다시 보내기가 막힌 이유의 문구(06 4-10). 이때는 목록을 다시 읽고 버튼을 없애요
export const RESEND_BLOCKED: Record<string, string> = {
  RESEND_USED: "이 문자는 더 다시 보낼 수 없어요",
  INVALID_STATE: "이미 상태가 바뀌었어요. 다시 불러올게요",
}
