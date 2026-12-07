import type {
  NoticeFailureCause,
  NoticeLine,
  SentRequestBody,
  SentRequestStep,
} from "@/api/sent-requests"
import { timeLeft } from "@/lib/room-end"

// 보낸 쪽 통지 상태 한 줄의 화면 말(06 NOTI-4a·4b, 03 K "보낸 사람에게", #536).
// "발송 성공"·"다시 보냈어요"라는 말은 쓰지 않아요(받았다는 오해). 문자를 껐는지 수신 거부인지도 말하지 않아요.
export const LINE_TEXT: Record<NoticeLine, string> = {
  SOON: "곧 보낼게요",
  LATER: "아침에 보낼게요",
  SENT: "보냈어요 · 받았는지 확인 중",
  DELIVERED: "받았어요",
  VIEWED: "열어 봤어요",
  // 업체가 확인한 실패와 결과를 3일 동안 모른 경우를 함께 담아요. 받지 않았다는 확정이 아니에요(decisions 2026-12-07)
  FAILED: "문자 전달을 확인하지 못했어요",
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
// 이력 한 칸의 시각들. 저장된 시각이 없으면 그 칸은 비워요(시각을 만들어 내지 않음).
// 실패 시각은 원인에 따라 말이 달라요(failedLabel)
const TIMES = [
  ["requestedAt", "보낼 준비"],
  ["sentAt", "보냄"],
  ["deliveredAt", "받음"],
  ["viewedAt", "열어 봄"],
  ["failedAt", ""],
] as const satisfies readonly (readonly [keyof SentRequestStep, string])[]

// 실패 시각의 말: 우리 쪽 원인이면 "보내지 못함", 원인이 없으면(받는 쪽 실패 또는 결과 모름) "전달 확인 못 함"
const failedLabel = (cause: NoticeFailureCause | null | undefined) =>
  cause ? "보내지 못함" : "전달 확인 못 함"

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
        if (!at) return []
        return [
          {
            label: key === "failedAt" ? failedLabel(s.failureCause) : label,
            at,
          },
        ]
      }),
    }))
}

// 줄이 "문자 전달을 확인하지 못했어요"일 때 그 줄을 정한 문자(취소하지 않은 마지막 문자 통지)
function lastFailedSms(steps: readonly SentRequestStep[]) {
  const sms = steps.filter(
    (x) => x.channel === "SMS" && x.status !== "CANCELLED",
  )
  const last = sms[sms.length - 1]
  return last?.status === "FAILED" ? last : undefined
}

// 실패 원인의 말(06 4-9 failureCause). 상대가 받지 않았다거나 협조하지 않았다고 단정하지 않아요(decisions 2026-12-07)
const FAILED_CAUSE_TEXT = {
  OPERATIONAL:
    "문자 서비스 쪽 문제로 보내지 못했어요. 상대 쪽 문제가 아니에요.",
  OPERATIONAL_SUSPECTED:
    "문자 서비스 쪽 문제로 보내지 못한 것으로 보여요. 원인은 확인되지 않았어요.",
  UNKNOWN:
    "상대에게 전달됐는지 확인하지 못했어요. 받지 않았다는 뜻은 아니에요.",
} as const satisfies Record<NoticeFailureCause | "UNKNOWN", string>

// 줄 아래 안내(줄이 FAILED일 때만). 버튼을 띄울지는 서버 resend 그대로 쓰고 횟수·원인으로 다시 정하지 않아요
// - 다시 보낼 수 있고 원인이 없으면(결과를 모른 경우일 수 있음) 같은 문자를 두 번 받을 수 있다고 알려요
// - 우리 쪽 원인은 혼자 진행의 근거가 아니라 요청이 그대로 기다려요(03 1-1 ⑤, #588)
// - 상대가 서비스 안 알림을 받는 회원이면 그 알림을 열 때 줄이 "열어 봤어요"가 되고 기다림이 시작돼요(NoticeLine, 06 NOTI-3c).
//   실패한 문자의 링크를 여는 것은 열람으로 적히지 않아서(보낸 문자만 열람이 됨, NoticeWaitStart) 링크는 말하지 않아요
export function failedGuide(
  s: Pick<SentRequestBody, "line" | "status" | "resend" | "history">,
): string[] {
  if (s.line !== "FAILED") return []
  const cause = lastFailedSms(s.history)?.failureCause ?? null
  const guide: string[] = [FAILED_CAUSE_TEXT[cause ?? "UNKNOWN"]]
  if (s.resend) {
    if (!cause)
      guide.push(
        "앞 문자가 늦게 도착했다면 상대가 같은 문자를 두 번 받을 수 있어요.",
      )
  } else {
    guide.push("지금은 다시 보낼 수 없어요.")
  }
  if (cause && s.status === "WAITING")
    guide.push(
      "이 실패만으로는 혼자 진행이 열리지 않고, 요청은 그대로 기다려요.",
    )
  if (s.history.some((x) => x.channel === "IN_APP" && x.status !== "CANCELLED"))
    guide.push(
      "상대가 서비스 안 알림을 열면 '열어 봤어요'로 바뀌고 그때부터 답을 기다려요.",
    )
  return guide
}

// 다시 보내기가 막힌 이유의 문구(06 4-10). 이때는 목록을 다시 읽고 버튼을 없애요
export const RESEND_BLOCKED: Record<string, string> = {
  RESEND_USED: "이 문자는 더 다시 보낼 수 없어요",
  INVALID_STATE: "이미 상태가 바뀌었어요. 다시 불러올게요",
}
