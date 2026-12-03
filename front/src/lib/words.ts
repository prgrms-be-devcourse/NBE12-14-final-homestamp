// 화면에 보이는 말(요구사항명세 5-0 '사용자 말'): "측" 대신 "세입자 쪽 / 집주인 쪽".
// 저장 값(임차인·임대인)은 그대로 두고 보여 줄 때만 바꿔요.
export const sideText = (side?: string) =>
  !side
    ? "상대 쪽"
    : side === "임차인"
      ? "세입자 쪽"
      : side === "임대인"
        ? "집주인 쪽"
        : `${side} 쪽`
// 서버 시각(ISO) → "11월 26일"(한국 날짜)
export const monthDay = (iso: string) => {
  const [, m, d] = new Date(iso)
    .toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" })
    .split("-")
  return `${Number(m)}월 ${Number(d)}일`
}
const recordTimeInSeoul = new Intl.DateTimeFormat("ko-KR", {
  timeZone: "Asia/Seoul",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
})

// 브라우저마다 날짜 구분자와 오전·오후 표기가 달라 날짜와 시각의 값만 받아 조합해요.
export function koreanRecordTime(ms: number, hour12: boolean) {
  const { year, month, day, hour, minute } = Object.fromEntries(
    recordTimeInSeoul.formatToParts(ms).map(({ type, value }) => [type, value]),
  )
  if (!hour12) return `${year}. ${month}. ${day}. ${hour}:${minute}`
  const h = Number(hour)
  return `${year}. ${Number(month)}. ${Number(day)}. ${h < 12 ? "오전" : "오후"} ${h % 12 || 12}:${minute}`
}
// 사람을 가리킬 때의 이름(GLOSSARY: 임차인·임대인은 호실을 만들 때 고르는 버튼 말고는 쓰지 않음).
export const sideName = (side?: string) =>
  side === "임차인" ? "세입자" : side === "임대인" ? "집주인" : (side ?? "상대")
// 받침에 맞는 주격 조사: "집주인이", "세입자가"
export const withSubject = (word: string) => {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  const final = code >= 0 && code <= 11171 && code % 28 !== 0
  return `${word}${final ? "이" : "가"}`
}
// 받침에 맞는 목적격 조사: "집주인을", "세입자를"
export const withObject = (word: string) => {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  const final = code >= 0 && code <= 11171 && code % 28 !== 0
  return `${word}${final ? "을" : "를"}`
}
// 하자·점검 항목 응답 상태의 화면 말(08-화면-기본-틀 1장·9장)
export const ackText = (ack: string) =>
  (
    ({
      "확인 대기": "확인 기다림",
      확인됨: "확인 ✓",
      "보충 요청": "보충 요청됨",
      이견: "이견",
      "상대 미확인": "확인 없음",
    }) as Record<string, string>
  )[ack] ?? ack

// 제안의 머리 줄: "현재 제안 2회 · 세입자 쪽 · 11/20"
export function proposalHead(
  label: string,
  round: number | undefined,
  who: string,
  ...more: (string | undefined)[]
) {
  // 회차를 모르면(서버가 합의된 안에는 회차를 주지 않음) 지어내지 않고 빼요(F-7: 합의 뒤 "1회"로 보이던 것)
  return [round ? `${label} ${round}회` : label, who, ...more]
    .filter(Boolean)
    .join(" · ")
}

// 기다림 단계의 화면 말(03 1-1): 재통지 → "다시 알렸어요", 미확인 → "확인 없음"
export interface WaitLabelOptions {
  // "세입자"처럼 누가 답하지 않았는지
  who?: string
  // 미확인에 "72시간 동안 답이 오지 않았어요"를 붙일 때
  long?: boolean
  // 재통지 앞에 붙일 말(예: "확인 요청")
  remindPrefix?: string
}
export function waitLabel(
  stage: "재통지" | "미확인",
  { who, long, remindPrefix }: WaitLabelOptions = {},
) {
  if (stage === "재통지")
    return remindPrefix ? `${remindPrefix} · 다시 알렸어요` : "다시 알렸어요"
  return `${who ? `${who} ` : ""}확인 없음${long ? " · 72시간 동안 답이 오지 않았어요" : ""}`
}
