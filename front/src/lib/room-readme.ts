import type {
  PendingCorrectionBody,
  RecordActionBody,
  RecordFileBody,
  RecordPhotoBody,
} from "@/api/downloads"
import { actionLabel } from "@/api/http-timeline"
import { erasedPhotoText } from "@/lib/photos"

// 내려받기 ZIP의 읽어보기.html(DL-2, 시나리오 DL-2a). 기록.json과 같은 record로 만들고, 사진은 ZIP 안의
// 상대 경로(사진/<photoId>.jpg)로 걸어 인터넷 없이 열려요. 외부 글꼴·스크립트·CDN은 쓰지 않아요(04 화면 줄).
// 사람이 읽고 인쇄(PDF로 저장)하는 사본이라 기준은 늘 기록.json이고, 이 파일은 그 내용을 보여 주기만 해요.

export const README_FILE = "읽어보기.html"

export interface ReadmePhotoState {
  // 받는 도중 지워져 파일이 없는 사진
  erased: readonly string[]
  // 다시 받아도 받지 못한 사진
  missing: readonly string[]
  // 받은 원본의 지문값이 기록과 다른 사진
  mismatched: readonly string[]
}

const SIDE: Record<string, string> = { TENANT: "임차인", LANDLORD: "임대인" }
const ROOM_STATUS: Record<string, string> = {
  LIVING: "거주 중",
  ENDED: "거주 종료",
  SETTLED: "정산 완료",
}
const TARGET: Record<string, string> = {
  ROOM_RECORD: "호실 기록",
  PARTY: "당사자",
  LINK: "링크",
  ROOM_PART: "부위",
  NOTICE: "알림",
  REPAIR_CASE: "수리 건",
  PAYMENT: "지불",
  INSPECTION: "점검",
  INSPECTION_ITEM: "점검 항목",
  SETTLEMENT: "정산",
  SETTLEMENT_ITEM: "정산 항목",
  SETTLEMENT_TRANSFER: "송금",
  PROPOSAL: "비용 제안",
  RESPONSE_REQUEST: "확인 요청",
  CORRECTION_REQUEST: "고친 내용",
  CAUSE_NOTE: "원인 설명",
}
const CORRECTION_STATUS: Record<string, string> = {
  WAITING: "상대 확인 전",
  REJECTED: "동의하지 않음",
  UNCONFIRMED: "확인 없음",
}
const ANSWER: Record<string, string> = {
  ACK: "맞아요",
  NEED_MORE: "보류",
  DISPUTE: "이견",
}
// 아직 답이 없음(PENDING)·미확인(UNCONFIRMED)은 상태 칸이 이미 뜻을 전해서 응답으로 붙이지 않아요
const NO_ANSWER = new Set(["PENDING", "UNCONFIRMED"])

// 기록에 든 글은 사람이 쓴 것이라 모두 이스케이프해요(파일을 열 때 스크립트가 돌지 않게)
const esc = (v: unknown) =>
  String(v ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;")
// 경로 조각마다 주소용으로 바꿔요(한글 파일 이름 그대로 두면 일부 브라우저가 못 찾음)
const fileHref = (file: string) =>
  file.split("/").map(encodeURIComponent).join("/")

const KST = new Intl.DateTimeFormat("ko-KR", {
  timeZone: "Asia/Seoul",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
})
const when = (iso: string | null | undefined) => {
  if (!iso) return ""
  const t = Date.parse(iso)
  return Number.isNaN(t) ? iso : `${KST.format(t)} (한국 시각)`
}
const side = (s: string | null | undefined) =>
  s ? (SIDE[s] ?? s) : "서버·운영"
const targetText = (t: { kind: string; id: string } | null | undefined) =>
  t ? `${TARGET[t.kind] ?? t.kind} · ${t.id.slice(0, 8)}` : "호실 기록"
const valueText = (v: unknown) =>
  v === null || v === undefined
    ? "-"
    : typeof v === "object"
      ? JSON.stringify(v)
      : String(v)

function photoFigure(
  { photoId, sha256, file: actionFile }: RecordActionBody["photos"][number],
  byId: Map<string, RecordPhotoBody>,
  state: ReadmePhotoState,
) {
  const p = byId.get(photoId)
  const file = p ? p.file : actionFile
  const caption = `<figcaption><code>${esc(sha256)}</code></figcaption>`
  // 지운 사진은 회원 화면·링크 화면과 같은 흔적 문구("개인정보 때문에 지운 사진 · 측 · 시각", 03 불변식 16)
  if (p?.erased || !file)
    return `<figure class="gone"><div class="ph">${esc(p?.erased ? erasedPhotoText(p.erased, when(p.erased.at)) : "지운 사진")}</div>${caption}</figure>`
  if (state.erased.includes(photoId))
    return `<figure class="gone"><div class="ph">받는 도중 지워진 사진</div>${caption}</figure>`
  if (state.missing.includes(photoId))
    return `<figure class="gone"><div class="ph">받지 못한 사진</div>${caption}</figure>`
  const warn = state.mismatched.includes(photoId)
    ? `<p class="warn">받은 사진의 지문값이 기록과 달라요</p>`
    : ""
  return `<figure><a href="${esc(fileHref(file))}"><img src="${esc(fileHref(file))}" alt="사진 ${esc(photoId.slice(0, 8))}" loading="lazy"></a>${warn}${caption}</figure>`
}

function actionBlock(
  a: RecordActionBody,
  byId: Map<string, RecordPhotoBody>,
  state: ReadmePhotoState,
) {
  const payload = Object.entries(a.payload ?? {})
    .map(([k, v]) => `<dt>${esc(k)}</dt><dd>${esc(valueText(v))}</dd>`)
    .join("")
  const photos = (a.photos ?? [])
    .map((p) => photoFigure(p, byId, state))
    .join("")
  return `<li class="action">
<div class="head"><span class="at">${esc(when(a.at))}</span><strong>${esc(actionLabel(a.type))}</strong><span class="by">${esc(side(a.side))}</span></div>
<p class="target">${esc(targetText(a.target))}</p>
${a.reason ? `<p class="reason">사유: ${esc(a.reason)}</p>` : ""}
${payload ? `<dl>${payload}</dl>` : ""}
${photos ? `<div class="photos">${photos}</div>` : ""}
</li>`
}

function correctionRow(c: PendingCorrectionBody) {
  const answer =
    c.answer && !NO_ANSWER.has(c.answer) ? (ANSWER[c.answer] ?? c.answer) : ""
  return `<tr>
<td>${esc(when(c.createdAt))}</td>
<td>${esc(targetText(c.target))}<br><code>${esc(c.field)}</code></td>
<td>${esc(valueText(c.newValue))}</td>
<td>${esc(side(c.requestedBy))}${c.reason ? `<br>${esc(c.reason)}` : ""}</td>
<td>${esc(CORRECTION_STATUS[c.status] ?? c.status)}${answer ? ` · ${esc(answer)}` : ""}${c.answerReason ? `<br>${esc(c.answerReason)}` : ""}${c.answeredAt ? `<br>${esc(when(c.answeredAt))}` : ""}</td>
</tr>`
}

const STYLE = `
:root{color-scheme:light;--ink:#1d1d1f;--muted:#6b6b70;--line:#dcdce0;--soft:#f4f4f6;--warn:#b3261e}
*{box-sizing:border-box}
body{margin:0;background:#fff;color:var(--ink);font:15px/1.6 "Apple SD Gothic Neo","Malgun Gothic","Noto Sans KR",system-ui,sans-serif}
main{max-width:860px;margin:0 auto;padding:24px 16px 48px}
h1{font-size:22px;margin:0 0 4px}h2{font-size:17px;margin:32px 0 12px;padding-bottom:6px;border-bottom:2px solid var(--ink)}
.meta{color:var(--muted);margin:0}.notice{background:var(--soft);padding:12px 14px;border-radius:8px;margin:16px 0}
.bar{display:flex;flex-wrap:wrap;gap:8px 12px;align-items:center;margin:16px 0}
button{font:inherit;padding:8px 16px;border:1px solid var(--ink);border-radius:8px;background:var(--ink);color:#fff;cursor:pointer}
.hint{color:var(--muted);font-size:13px}
ol{list-style:none;margin:0;padding:0}
.action{border-top:1px solid var(--line);padding:12px 0;break-inside:avoid}
.head{display:flex;flex-wrap:wrap;gap:4px 12px;align-items:baseline}.at,.by,.target{color:var(--muted);font-size:13px}.target{margin:2px 0 0}
.reason{margin:6px 0 0}
dl{display:grid;grid-template-columns:max-content 1fr;gap:2px 12px;margin:8px 0 0;font-size:13px}dt{color:var(--muted)}dd{margin:0;overflow-wrap:anywhere}
.photos{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:10px;margin-top:10px}
figure{margin:0;break-inside:avoid}img{display:block;width:100%;height:160px;object-fit:cover;border-radius:6px;background:var(--soft)}
.ph{display:flex;align-items:center;justify-content:center;height:160px;border:1px dashed var(--line);border-radius:6px;color:var(--muted);font-size:13px;text-align:center;padding:8px}
figcaption code{display:block;font-size:10px;color:var(--muted);overflow-wrap:anywhere;margin-top:4px}
.warn{color:var(--warn);font-size:12px;margin:4px 0 0}
.table{overflow-x:auto}table{width:100%;border-collapse:collapse;font-size:13px}th,td{border-top:1px solid var(--line);padding:8px 6px;text-align:left;vertical-align:top;overflow-wrap:anywhere}th{color:var(--muted);font-weight:600}
code{font-family:ui-monospace,Menlo,Consolas,monospace}
footer{margin-top:40px;color:var(--muted);font-size:12px}
@media print{
  @page{size:A4;margin:14mm}
  body{font-size:11pt}main{max-width:none;padding:0}
  .bar{display:none}
  .notice{border:1px solid var(--line);background:none}
  h2{break-after:avoid}
  img,.ph{height:42mm}
  .photos{grid-template-columns:repeat(3,1fr)}
  a{color:inherit;text-decoration:none}
}`

export function buildReadmeHtml(
  record: RecordFileBody,
  state: ReadmePhotoState,
  roomName?: string,
) {
  const byId = new Map(record.photos.map((p) => [p.photoId, p]))
  const corrections = record.pendingCorrections ?? []
  const title = `홈스탬프 기록 사본${roomName ? ` · ${roomName}` : ""}`
  const actions = record.actions
    .map((a) => actionBlock(a, byId, state))
    .join("\n")
  return `<!doctype html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(title)}</title>
<style>${STYLE}</style>
</head>
<body>
<main>
<h1>${esc(title)}</h1>
<p class="meta">내 측 ${esc(side(record.mySide))} · 호실 상태 ${esc(ROOM_STATUS[record.roomStatus] ?? record.roomStatus)} · 만든 시각 ${esc(when(record.exportedAt))}</p>
<p class="notice">${esc(record.notice)}</p>
<div class="bar"><button type="button" onclick="window.print()">인쇄 / PDF로 저장</button><span class="hint">인쇄 창에서 대상을 "PDF로 저장"으로 고르면 PDF 파일이 돼요.</span></div>

<h2>행동 기록 ${record.actions.length}건</h2>
${record.actions.length ? `<ol>${actions}</ol>` : `<p class="meta">남긴 행동이 없어요.</p>`}

${
  corrections.length
    ? `<h2>확인 전 고친 내용 ${corrections.length}건</h2>
<p class="meta">상대가 아직 확인하지 않아 위 기록에는 반영되지 않은 내용이에요.</p>
<div class="table"><table><thead><tr><th>고친 시각</th><th>대상 · 칸</th><th>새 값</th><th>고친 측 · 사유</th><th>상태</th></tr></thead><tbody>${corrections.map(correctionRow).join("")}</tbody></table></div>`
    : ""
}

<footer>
<p>이 파일은 함께 받은 기록.json을 사람이 읽기 쉽게 보여 주는 사본이에요. 기준은 기록.json이에요.</p>
<p>사진 아래 글자는 원본 사진의 지문값(SHA-256)이에요. 사진 폴더의 파일을 <code>shasum -a 256</code>(Windows는 <code>certutil -hashfile 파일 SHA256</code>)으로 계산하면 같은 값이 나와요.</p>
</footer>
</main>
</body>
</html>
`
}
