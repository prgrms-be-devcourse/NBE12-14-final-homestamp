// 다시 확인 요청 규칙(03 G '응답과 그 뒤'·'다시 확인 요청의 한도'). 수리 건·지불·점검 항목이 같이 써요.
export const REASK_DAYS = 7
export function reaskWaitDays(reaskedAt?: string, now = Date.now()) {
  if (!reaskedAt) return 0
  const left = Date.parse(reaskedAt) + REASK_DAYS * 86_400_000 - now
  return left > 0 ? Math.ceil(left / 86_400_000) : 0
}
// 서버는 다음 가능 시각(nextRerequestAt)을 주고, 화면은 마지막 보충·다시 요청 시각(reaskedAt)으로 세요. 그 시각에서 7일을 빼요
export const reaskedAtOf = (next?: string | null) =>
  next
    ? new Date(Date.parse(next) - REASK_DAYS * 86_400_000).toISOString()
    : undefined
// 다시 요청할 수 있게 되는 시각(한국 시각) "12월 9일 오후 3:05". 보충·다시 요청을 한 적이 없으면 undefined
export function reaskFromText(reaskedAt?: string) {
  if (!reaskedAt) return undefined
  const ms = Date.parse(reaskedAt)
  if (Number.isNaN(ms)) return undefined
  return new Date(ms + REASK_DAYS * 86_400_000).toLocaleString("ko-KR", {
    timeZone: "Asia/Seoul",
    month: "long",
    day: "numeric",
    hour: "numeric",
    minute: "2-digit",
  })
}
export function assertCanReask(reaskedAt: string | undefined, now: number) {
  const days = reaskWaitDays(reaskedAt, now)
  if (days > 0) throw new Error(`${days}일 뒤 다시 요청할 수 있어요.`)
}
// 다시 요청에는 새 근거가 하나 이상 있어야 해요(03 G: "같은 요청 반복 방지").
// 이미 올린 사진, 이미 남긴 설명(원래 설명·이전 보충)과 같은 것은 새 근거로 치지 않아요.
export const NEW_EVIDENCE_REQUIRED =
  "새 사진이나 새 설명을 하나 이상 더해 주세요. 이미 남긴 사진이나 설명과 같은 것은 보충이 되지 않아요."
export function newEvidence(
  data: { text: string; photos: string[] },
  had: { texts: (string | undefined)[]; photos: string[] },
) {
  const norm = (t?: string) => (t ?? "").replace(/\s+/g, " ").trim()
  const text = norm(data.text)
  const photos = data.photos.filter((p) => !had.photos.includes(p))
  const freshText = text && !had.texts.some((t) => norm(t) === text) ? text : ""
  if (!freshText && !photos.length) throw new Error(NEW_EVIDENCE_REQUIRED)
  return { text: freshText, photos }
}
