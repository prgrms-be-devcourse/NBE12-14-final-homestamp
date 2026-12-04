import type {
  PendingCorrectionBody,
  ReadmeReport,
  RecordActionBody,
  RecordFileBody,
  RecordPhotoBody,
} from "@/api/downloads"
import type { InspectionDetailBody } from "@/api/http-inspection-view"
import type { ServerPhotoCard } from "@/api/http-photo-view"
import type {
  RepairCaseDetailBody,
  ServerProposalLine,
} from "@/api/http-repair-view"
import type { SettlementDetailBody } from "@/api/http-settlement-view"
import { actionLabel } from "@/api/http-timeline"
import { erasedPhotoText } from "@/lib/photos"
import { plainText } from "@/lib/plain-words"
import { koreanRecordTime } from "@/lib/words"

// 내려받기 ZIP의 읽어보기.html(DL-2, 시나리오 DL-2a): "우리 집 기록 보고서".
// 기록.json에는 제목·설명·금액이 없어서 내려받을 때 화면 조회 API로 받은 내용(report)을 더해 점검·수리·정산별로 묶어요.
// 기준은 늘 함께 받은 기록.json이고 이 파일은 사람이 읽고 인쇄(PDF로 저장)하는 사본이에요.
// 사진은 ZIP 안의 상대 경로(사진/<photoId>.jpg)로 걸어 인터넷 없이 열려요. 외부 글꼴·스크립트·CDN은 쓰지 않아요(04 화면 줄).
// 사진 지문값(SHA-256)은 대조용 값이라 기록.json에만 두고 여기서는 보이지 않아요. 받을 때 지문값이 다른 사진만 그 자리에 알려요.

export const README_FILE = "읽어보기.html"

export interface ReadmePhotoState {
  // 받는 도중 지워져 파일이 없는 사진
  erased: readonly string[]
  // 다시 받아도 받지 못한 사진
  missing: readonly string[]
  // 받은 원본의 지문값이 기록과 다른 사진
  mismatched: readonly string[]
}

type Tone = "wait" | "progress" | "done" | "alert"

const SIDE: Record<string, string> = { TENANT: "세입자", LANDLORD: "집주인" }
const ROOM_STATUS: Record<string, string> = {
  LIVING: "거주 중",
  ENDED: "거주 종료",
  SETTLED: "정산 완료",
}
const REPAIR_STATUS: Record<string, [string, Tone]> = {
  NOT_STARTED: ["수리 시작 전", "wait"],
  IN_PROGRESS: ["고치는 중", "progress"],
  CLOSE_WAIT: ["수리 끝 확인 기다림", "wait"],
  DONE: ["수리 끝", "done"],
}
const DEFECT_ACK: Record<string, [string, Tone]> = {
  PENDING: ["하자 확인 기다림", "wait"],
  ACK: ["하자 확인됨", "done"],
  NEED_MORE: ["보충 요청됨", "wait"],
  DISPUTE: ["하자 이견", "alert"],
  UNCONFIRMED: ["하자 확인 없음", "wait"],
}
const ITEM_ACK: Record<string, [string, Tone]> = {
  PENDING: ["확인 기다림", "wait"],
  ACK: ["확인됨", "done"],
  NEED_MORE: ["보충 요청됨", "wait"],
  DISPUTE: ["이견", "alert"],
  UNCONFIRMED: ["확인 없음", "wait"],
}
const MONEY_STATUS: Record<string, [string, Tone]> = {
  UNDECIDED: ["수리비 정하기 전", "wait"],
  PENDING: ["수리비 답 기다림", "wait"],
  AGREED: ["수리비 합의", "done"],
  DISPUTE: ["수리비 이견", "alert"],
  NO_COST: ["비용 없음", "done"],
}
const INSPECTION_STATUS: Record<string, [string, Tone]> = {
  DRAFT: ["작성 중", "wait"],
  REQUESTED: ["확인 기다림", "wait"],
  LOCKED: ["확인 끝", "done"],
}
const SETTLEMENT_ITEM: Record<string, [string, Tone]> = {
  PENDING: ["답 기다림", "wait"],
  AGREED: ["합의", "done"],
  DISPUTE: ["이견", "alert"],
  EXCLUDED: ["뺌", "progress"],
}
const ANSWER: Record<string, string> = {
  ACK: "맞아요",
  NEED_MORE: "더 필요해요",
  DISPUTE: "사실과 달라요",
}
// 보고서에서는 수리 끝을 확인하는 행동을 수리 말로 바꿔요. 나머지는 경과 화면과 같은 이름이에요
const ACTION: Record<string, string> = {
  RESPOND_DEFECT: "하자 답",
  REQUEST_CLOSE: "수리 끝 확인 요청",
  CONFIRM_CLOSE: "수리 끝 확인",
  CLOSE_ALONE: "혼자 수리 끝",
  RECORD_PAYMENT: "지불 기록",
  RESPOND_AMOUNT: "지불 확인",
  PROPOSE: "수리비 나누기 제안",
  AGREE: "수리비 합의",
  DISPUTE_PROPOSAL: "수리비 이견",
}
const TARGET: Record<string, string> = {
  ROOM_RECORD: "호실",
  PARTY: "상대",
  ROOM_PART: "부위",
  REPAIR_CASE: "수리",
  PAYMENT: "지불",
  INSPECTION: "점검",
  INSPECTION_ITEM: "점검 항목",
  SETTLEMENT: "정산",
  SETTLEMENT_ITEM: "정산 항목",
  SETTLEMENT_TRANSFER: "송금",
  PROPOSAL: "수리비",
  CAUSE_NOTE: "원인 설명",
  PROGRESS_NOTE: "진행 상황",
}
const FIELD: Record<string, string> = {
  title: "제목",
  description: "설명",
  roomPartId: "부위",
  amount: "금액",
  paidOn: "지불한 날",
}
const CORRECTION_STATUS: Record<string, [string, Tone]> = {
  WAITING: ["상대 확인 전", "wait"],
  REJECTED: ["동의하지 않음", "alert"],
  UNCONFIRMED: ["확인 없음", "wait"],
}
const LINE: Record<string, string> = {
  TENANT: "세입자",
  LANDLORD: "집주인",
  THIRD_PARTY: "제3자",
}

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

const parts = (iso: string) =>
  Object.fromEntries(
    new Intl.DateTimeFormat("ko-KR", {
      timeZone: "Asia/Seoul",
      year: "numeric",
      month: "numeric",
      day: "numeric",
    })
      .formatToParts(Date.parse(iso))
      .map((p) => [p.type, p.value]),
  )
// "2026. 12. 4."
const day = (iso: string | null | undefined) => {
  if (!iso || Number.isNaN(Date.parse(iso))) return iso ?? ""
  const { year, month, day: d } = parts(iso)
  return `${year}. ${month}. ${d}.`
}
// "12/4"
const shortDay = (iso: string) => {
  if (Number.isNaN(Date.parse(iso))) return iso
  const { month, day: d } = parts(iso)
  return `${month}/${d}`
}
// "2026. 12. 04. 09:43 (한국 시각)"
const when = (iso: string | null | undefined) => {
  if (!iso) return ""
  const t = Date.parse(iso)
  return Number.isNaN(t) ? iso : `${koreanRecordTime(t, false)} (한국 시각)`
}
// 날짜만 있는 값("2026-12-04")
const date = (ymd: string) => ymd.replaceAll("-", ". ") + "."
const won = (n: number) => `${n.toLocaleString("ko-KR")}원`
const tag = ([text, tone]: [string, Tone]) =>
  `<span class="tag ${tone}">${esc(text)}</span>`
const of = (table: Record<string, [string, Tone]>, key: string) =>
  table[key] ?? ([key, "wait"] as [string, Tone])

function photoFigure(
  photoId: string,
  label: string,
  byId: Map<string, RecordPhotoBody>,
  state: ReadmePhotoState,
) {
  const p = byId.get(photoId)
  // 지운 사진은 회원 화면·링크 화면과 같은 흔적 문구("개인정보 때문에 지운 사진 · 측 · 시각", 03 불변식 16)
  if (p?.erased || !p?.file)
    return `<figure class="gone"><div class="ph">${esc(p?.erased ? erasedPhotoText(p.erased, when(p.erased.at)) : "지운 사진")}</div></figure>`
  if (state.erased.includes(photoId))
    return `<figure class="gone"><div class="ph">받는 도중 지워진 사진</div></figure>`
  if (state.missing.includes(photoId))
    return `<figure class="gone"><div class="ph">받지 못한 사진</div></figure>`
  const warn = state.mismatched.includes(photoId)
    ? `<figcaption class="warn">받은 사진이 기록과 달라요. 다시 받아 주세요</figcaption>`
    : `<figcaption>${esc(label)}</figcaption>`
  const href = esc(fileHref(p.file))
  return `<figure><a href="${href}"><img src="${href}" alt="${esc(label)}" loading="lazy"></a>${warn}</figure>`
}

interface Ctx {
  record: RecordFileBody
  byId: Map<string, RecordPhotoBody>
  state: ReadmePhotoState
  // 사람 이름: 내 측이면 "세입자(나)"
  who: (side: string | null | undefined) => string
  // 기록 대상 ID → 수리 건(지불·수리비 안·원인 설명도 그 수리 건으로)
  repairOf: Map<string, RepairCaseDetailBody>
}

const photosOf = (
  cards: readonly ServerPhotoCard[] | undefined,
  label: (c: ServerPhotoCard) => string,
  ctx: Ctx,
) =>
  (cards ?? [])
    .filter((c) => ctx.byId.has(c.id))
    .sort((a, b) => a.sortOrder - b.sortOrder)
    .map((c) => photoFigure(c.id, label(c), ctx.byId, ctx.state))
    .join("")

const linesText = (lines: readonly ServerProposalLine[] | undefined) =>
  (lines ?? [])
    .map(
      (l) =>
        `${l.kind === "THIRD_PARTY" && l.thirdPartyLabel ? l.thirdPartyLabel : (LINE[l.kind] ?? l.kind)} ${won(l.amount)}`,
    )
    .join(" · ")

function moneyBlock(r: RepairCaseDetailBody, ctx: Ctx) {
  const m = r.money
  const rows: string[] = []
  if (m.payments?.length) {
    const pays = m.payments
      .map((p) => {
        const to =
          p.payee.kind === "VENDOR"
            ? "업체"
            : p.payee.kind === "COUNTERPART"
              ? "상대"
              : (p.payee.label ?? "제3자")
        const from =
          p.payer.kind === "THIRD_PARTY"
            ? (p.payer.label ?? "제3자")
            : ctx.who(p.payer.kind)
        const ok: [string, Tone] =
          p.response === "ACK"
            ? ["확인됨", "done"]
            : p.response === "DISPUTE"
              ? ["이견", "alert"]
              : ["확인 기다림", "wait"]
        return `<li>${esc(date(p.paidOn))} ${esc(from)} → ${esc(to)} <b>${esc(won(p.amount))}</b> ${tag(ok)}</li>`
      })
      .join("")
    rows.push(
      `<div class="kv"><span>지불</span><ul class="plain">${pays}</ul></div>`,
    )
  }
  if (m.status === "NO_COST")
    rows.push(`<div class="kv"><span>수리비</span><p>비용 없음</p></div>`)
  else if (m.agreed)
    rows.push(
      `<div class="kv"><span>나눈 금액</span><p>${esc(linesText(m.agreed.lines))}</p></div>`,
    )
  const offer = m.waiting ?? m.dispute?.proposal
  if (offer)
    rows.push(
      `<div class="kv"><span>${m.agreed ? "바꾸자는 안" : "제안한 나누기"}</span><p>${esc(linesText(offer.lines))} <span class="by">${esc(ctx.who(offer.proposedBySide))} 제안</span></p></div>`,
    )
  if (m.dispute)
    rows.push(
      `<div class="kv"><span>이견 사유</span><p>${esc(m.dispute.reason)}</p></div>`,
    )
  return rows.join("")
}

// 수리 건의 지난 일: 기록.json의 행동을 시각 순으로, 남긴 글(진행 상황·원인 설명·사유)을 함께
function repairTimeline(r: RepairCaseDetailBody, ctx: Ctx) {
  const notes = new Map(
    [...r.progressNotes, ...r.causeNotes].map((n) => [n.createdAt, n.text]),
  )
  const rows = ctx.record.actions
    .filter((a) => a.target && ctx.repairOf.get(a.target.id) === r)
    .map((a) => {
      const answer = a.payload?.answer
      const extra =
        typeof answer === "string" && ANSWER[answer]
          ? ` · ${ANSWER[answer]}`
          : ""
      const text = a.type === "REGISTER" ? null : (a.reason ?? notes.get(a.at))
      return `<li><span class="when">${esc(shortDay(a.at))}</span><span><b>${esc(labelOf(a.type))}</b>${esc(extra)} <span class="by">${esc(ctx.who(a.side))}</span>${text ? `<q>${esc(text)}</q>` : ""}</span></li>`
    })
  return rows.length
    ? `<details class="more"><summary>지난 일 보기</summary><ol class="tl">${rows.join("")}</ol></details>`
    : ""
}

function repairCard(r: RepairCaseDetailBody, ctx: Ctx) {
  const c = r.content
  const tags = [
    tag(of(REPAIR_STATUS, r.status)),
    r.defect.ack === "ACK" ? "" : tag(of(DEFECT_ACK, r.defect.ack)),
    tag(of(MONEY_STATUS, r.money.status)),
  ].join("")
  const pics = photosOf(
    r.photos,
    (p) => (p.stage === "AFTER" ? "수리 후" : "수리 전"),
    ctx,
  )
  const closed = r.closeObjection
    ? `<div class="kv"><span>아직 안 됐어요</span><p>${esc(r.closeObjection.reason)} <span class="by">${esc(ctx.who(r.closeObjection.side))}</span></p></div>`
    : ""
  return `<article class="card">
<header><h3>${esc(c.title)}</h3><div class="tags">${tags}</div></header>
<p class="meta">${esc(c.partName)} · ${esc(day(r.createdAt))} ${esc(ctx.who(r.registeredBy))} 등록</p>
${c.description ? `<p class="desc">${esc(c.description)}</p>` : ""}
${pics ? `<div class="pics">${pics}</div>` : ""}
${closed}${moneyBlock(r, ctx)}
${repairTimeline(r, ctx)}
</article>`
}

const GROUPS: [string, (r: RepairCaseDetailBody) => boolean][] = [
  ["고치는 중", (r) => r.status === "IN_PROGRESS" || r.status === "CLOSE_WAIT"],
  ["수리 시작 전", (r) => r.status === "NOT_STARTED"],
  ["수리 끝", (r) => r.status === "DONE"],
]

function repairsSection(repairs: readonly RepairCaseDetailBody[], ctx: Ctx) {
  if (!repairs.length) return ""
  const groups = GROUPS.map(([name, f]) => {
    const xs = repairs
      .filter(f)
      .sort((a, b) => a.createdAt.localeCompare(b.createdAt))
    return xs.length
      ? `<h3 class="group">${esc(name)} <span>${xs.length}건</span></h3>${xs.map((r) => repairCard(r, ctx)).join("")}`
      : ""
  }).join("")
  return `<section>
<h2>수리 기록</h2>
<p class="lead">살면서 생기거나 나빠진 하자예요. 건마다 ‘지난 일 보기’를 누르면 누가 언제 무엇을 했는지 나와요.</p>
${groups}
</section>`
}

function inspectionSection(i: InspectionDetailBody, ctx: Ctx) {
  const name = i.kind === "MOVE_OUT" ? "퇴거 점검" : "입주 점검"
  const lead =
    i.kind === "MOVE_OUT"
      ? "나갈 때 남긴 집 상태예요."
      : "들어올 때 이미 있던 하자예요."
  const items = i.items
    .map((it) => {
      const pics = photosOf(it.photos, () => name.replace(" 점검", " 때"), ctx)
      const late = it.addedAfterEnd
        ? " · 거주 종료 뒤 더함"
        : it.addedAfterLock
          ? " · 잠긴 뒤 더함"
          : ""
      return `<article class="item">${pics ? `<div class="pics one">${pics}</div>` : `<div class="ph small">사진 없음</div>`}
<div><p class="part">${esc(it.version.partName)}</p><p>${esc(it.version.description)}</p><p class="meta">${esc(ctx.who(it.addedBy))} 남김${esc(late)} ${tag(of(ITEM_ACK, it.status))}</p></div></article>`
    })
    .join("")
  return `<section>
<h2>${esc(name)}</h2>
<p class="lead">${esc(day(i.createdAt))} ${esc(ctx.who(i.authorSide))} 작성 · ${esc(of(INSPECTION_STATUS, i.status)[0])} · ${esc(lead)} ${i.items.length}곳</p>
${items || `<p class="meta">남긴 하자가 없어요.</p>`}
</section>`
}

function settlementSection(
  s: SettlementDetailBody,
  repairs: Map<string, RepairCaseDetailBody>,
  ctx: Ctx,
) {
  const rows: string[] = []
  const deposit = s.deposit?.agreedAmount
  rows.push(
    `<div class="kv"><span>보증금</span><p>${deposit != null ? esc(won(deposit)) : s.deposit?.waiting ? `${esc(won(s.deposit.waiting.amount))} ${tag(["답 기다림", "wait"])}` : "정하기 전"}</p></div>`,
  )
  const items = (s.items ?? [])
    .map((it) => {
      const terms = it.agreed ?? it.waiting?.terms ?? it.last?.terms
      const name =
        (it.repairCaseId && repairs.get(it.repairCaseId)?.content.title) ||
        it.category ||
        terms?.reason ||
        "정산 항목"
      const sign = terms?.direction === "ADD" ? "+" : "-"
      return `<li>${esc(name)}${terms ? ` <b>${sign}${esc(won(terms.amount))}</b>` : ""} ${tag(of(SETTLEMENT_ITEM, it.status))}</li>`
    })
    .join("")
  if (items)
    rows.push(
      `<div class="kv"><span>보증금에서</span><ul class="plain">${items}</ul></div>`,
    )
  if (s.sheet?.calculatedAmount != null)
    rows.push(
      `<div class="kv"><span>돌려줄 돈</span><p><b>${esc(won(s.sheet.calculatedAmount))}</b></p></div>`,
    )
  const transfers = s.transfers
    .map(
      (t) =>
        `<li>${esc(date(t.paidOn))} ${t.direction === "REFUND" ? "돌려준 돈" : "더 낸 돈"} <b>${esc(won(t.amount))}</b> ${tag(t.response === "ACK" ? ["확인됨", "done"] : ["확인 기다림", "wait"])}</li>`,
    )
    .join("")
  if (transfers)
    rows.push(
      `<div class="kv"><span>송금</span><ul class="plain">${transfers}</ul></div>`,
    )
  return `<section>
<h2>정산</h2>
<p class="lead">${esc(day(s.createdAt))} 시작${s.finishRequestedBy ? ` · ${esc(ctx.who(s.finishRequestedBy))} 끝내기 요청` : ""}</p>
<article class="card">${rows.join("")}</article>
</section>`
}

function correctionsSection(list: readonly PendingCorrectionBody[], ctx: Ctx) {
  if (!list.length) return ""
  const rows = list
    .map((c) => {
      const subject =
        (c.target && ctx.repairOf.get(c.target.id)?.content.title) ||
        (c.target ? (TARGET[c.target.kind] ?? "기록") : "호실")
      const field = FIELD[c.field] ?? c.field
      const value =
        c.field === "roomPartId"
          ? "다른 부위로"
          : typeof c.newValue === "object"
            ? JSON.stringify(c.newValue)
            : String(c.newValue ?? "-")
      const answer =
        c.answer && ANSWER[c.answer] ? ` · ${ANSWER[c.answer]}` : ""
      return `<li class="card"><p><b>${esc(subject)}</b> · ${esc(field)} → “${esc(value)}”</p>
<p class="meta">${esc(when(c.createdAt))} ${esc(ctx.who(c.requestedBy))}${c.reason ? ` · ${esc(c.reason)}` : ""}</p>
<p>${tag(of(CORRECTION_STATUS, c.status))}${esc(answer)}${c.answerReason ? ` ${esc(c.answerReason)}` : ""}</p></li>`
    })
    .join("")
  return `<section>
<h2>확인 전 고친 내용 ${list.length}건</h2>
<p class="lead">상대가 아직 확인하지 않아 위 기록에는 반영되지 않은 내용이에요.</p>
<ol class="plain">${rows}</ol>
</section>`
}

const labelOf = (type: string) => plainText(ACTION[type] ?? actionLabel(type))

// 부록: 전체 기록 시간순. 보고서 내용을 받지 못했으면 사진도 여기 붙여 기록만으로 볼 수 있게 해요
function logRow(a: RecordActionBody, ctx: Ctx, withPhotos: boolean) {
  const subject = a.target
    ? (ctx.repairOf.get(a.target.id)?.content.title ??
      TARGET[a.target.kind] ??
      "기록")
    : "호실"
  const answer = a.payload?.answer
  const extra =
    typeof answer === "string" && ANSWER[answer] ? ` · ${ANSWER[answer]}` : ""
  const photos = withPhotos
    ? a.photos
        .map((p) => photoFigure(p.photoId, "사진", ctx.byId, ctx.state))
        .join("")
    : ""
  return `<li><span class="when">${esc(when(a.at))}</span><span><b>${esc(labelOf(a.type))}</b>${esc(extra)} <span class="by">${esc(ctx.who(a.side))} · ${esc(subject)}</span>${a.reason ? `<q>${esc(a.reason)}</q>` : ""}${photos ? `<span class="pics">${photos}</span>` : ""}</span></li>`
}

const STYLE = `
:root{color-scheme:light;--ink:#1f2a33;--sub:#5b6670;--line:#dde2e7;--soft:#f3f4f6;--brand:#22324a;
--wait:#7a5600;--wait-bg:#fdf3d3;--done:#1f6b45;--done-bg:#e3f2e9;--progress:#22324a;--progress-bg:#e7ecf3;--alert:#9b2c1f;--alert-bg:#fbe5e1}
*{box-sizing:border-box}
body{margin:0;background:#f6f7f9;color:var(--ink);font:15px/1.6 "Apple SD Gothic Neo","Malgun Gothic","Noto Sans KR",system-ui,sans-serif}
main{max-width:820px;margin:0 auto;padding:32px 18px 64px}
.cover{background:var(--brand);color:#fff;border-radius:18px;padding:28px 28px 24px}
.cover .kicker{margin:0;font-size:13px;opacity:.75}
.cover h1{margin:6px 0 4px;font-size:26px}
.cover .addr{margin:0;opacity:.85}
.facts{display:flex;flex-wrap:wrap;gap:8px 24px;margin:18px 0 0;padding:0;list-style:none;font-size:14px}
.facts b{display:block;font-size:12px;font-weight:500;opacity:.7}
.stats{display:grid;grid-template-columns:repeat(4,1fr);gap:10px;margin:16px 0 0}
.stat{background:#fff;border:1px solid var(--line);border-radius:14px;padding:14px 16px}
.stat b{display:block;font-size:22px}.stat span{color:var(--sub);font-size:13px}
.bar{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:12px;margin:18px 0 0;color:var(--sub);font-size:13px}
button{font:inherit;font-size:14px;padding:9px 16px;border:0;border-radius:10px;background:var(--brand);color:#fff;cursor:pointer}
.notice{background:var(--wait-bg);color:var(--wait);border-radius:12px;padding:12px 14px;margin:16px 0 0;font-size:14px}
section{margin-top:36px}
h2{font-size:19px;margin:0 0 4px}
.lead{margin:0 0 14px;color:var(--sub);font-size:14px}
h3.group{font-size:15px;margin:22px 0 10px;color:var(--sub)}h3.group span{font-weight:500}
.card,.item{background:#fff;border:1px solid var(--line);border-radius:14px;padding:16px 18px;margin-bottom:10px;break-inside:avoid}
.card header{display:flex;flex-wrap:wrap;justify-content:space-between;gap:6px 12px;align-items:flex-start}
.card h3{margin:0;font-size:16px}
.card p{margin:0}
.tags{display:flex;flex-wrap:wrap;gap:4px}
.tag{display:inline-block;font-size:12px;font-weight:600;padding:2px 8px;border-radius:999px;white-space:nowrap}
.tag.wait{color:var(--wait);background:var(--wait-bg)}.tag.done{color:var(--done);background:var(--done-bg)}
.tag.progress{color:var(--progress);background:var(--progress-bg)}.tag.alert{color:var(--alert);background:var(--alert-bg)}
.meta{margin:4px 0 0;color:var(--sub);font-size:13px}
.card .meta{margin-top:4px}.card .desc{margin-top:8px}
.pics{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:8px;margin-top:12px}
.pics.one{grid-template-columns:1fr;margin:0}
figure{margin:0;break-inside:avoid}
img{display:block;width:100%;aspect-ratio:4/3;object-fit:cover;border-radius:10px;background:var(--soft)}
figcaption{font-size:12px;color:var(--sub);margin-top:4px}figcaption.warn{color:var(--alert)}
.ph{display:flex;align-items:center;justify-content:center;aspect-ratio:4/3;border:1px dashed var(--line);border-radius:10px;color:var(--sub);font-size:13px;text-align:center;padding:8px}
.kv{display:grid;grid-template-columns:84px 1fr;gap:8px;margin-top:12px;padding-top:12px;border-top:1px solid var(--line);font-size:14px}
.kv>span{color:var(--sub)}
ul.plain,ol.plain{list-style:none;margin:0;padding:0}ul.plain li+li{margin-top:4px}
.more{margin-top:12px;font-size:14px}.more summary{cursor:pointer;color:var(--sub)}
.tl{list-style:none;margin:10px 0 0;padding:0 0 0 4px;border-left:2px solid var(--line)}
.tl li{display:flex;gap:10px;padding:4px 0 4px 12px;position:relative}
.tl li::before{content:"";position:absolute;left:-6px;top:12px;width:8px;height:8px;border-radius:50%;background:var(--brand)}
.when{color:var(--sub);min-width:38px;white-space:nowrap}.by{color:var(--sub);font-size:13px}
q{display:block;quotes:"“" "”"}
.item{display:grid;grid-template-columns:160px 1fr;gap:14px;align-items:start}
.item p{margin:0}.part{font-weight:700}
.appendix{background:#fff;border:1px solid var(--line);border-radius:14px;padding:4px 18px 8px}
.appendix summary{cursor:pointer;padding:12px 0;font-weight:600}
.log li{font-size:13px;flex-direction:column;gap:0}
footer{margin-top:32px;color:var(--sub);font-size:12px}footer p{margin:4px 0}
@media (max-width:560px){.stats{grid-template-columns:repeat(2,1fr)}.item{grid-template-columns:1fr}}
@media print{
  @page{size:A4;margin:14mm}
  body{background:#fff;font-size:10.5pt}main{max-width:none;padding:0}
  .cover,.tag,.notice{-webkit-print-color-adjust:exact;print-color-adjust:exact}
  .bar button{display:none}
  details>summary{list-style:none}
  details:not([open])>*:not(summary){display:block}
  .pics{grid-template-columns:repeat(4,1fr)}
  a{color:inherit;text-decoration:none}
}`

export function buildReadmeHtml(
  record: RecordFileBody,
  state: ReadmePhotoState,
  roomName?: string,
  report?: ReadmeReport,
) {
  const byId = new Map(record.photos.map((p) => [p.photoId, p]))
  const repairs = report?.repairs ?? []
  const repairOf = new Map<string, RepairCaseDetailBody>()
  for (const r of repairs) {
    repairOf.set(r.id, r)
    for (const p of r.money.payments ?? []) repairOf.set(p.id, r)
    for (const p of [
      r.money.agreed,
      r.money.waiting,
      r.money.last,
      r.money.previousAgreed,
      r.money.dispute?.proposal,
    ])
      if (p) repairOf.set(p.proposalId, r)
    for (const n of [...r.causeNotes, ...r.progressNotes]) repairOf.set(n.id, r)
  }
  const ctx: Ctx = {
    record,
    byId,
    state,
    repairOf,
    who: (side) =>
      !side
        ? "자동"
        : `${SIDE[side] ?? side}${side === record.mySide ? "(나)" : ""}`,
  }
  const room = report?.room
  const name = roomName || room?.alias || "우리 집"
  const title = `${name} · 우리 집 기록`
  const address = room
    ? [room.region.sido, room.region.sigungu, room.region.dong]
        .filter(Boolean)
        .join(" ")
    : ""
  const confirmed = repairs.reduce(
    (s, r) => s + (r.money.confirmedTotal ?? 0),
    0,
  )
  const count = (f: (r: RepairCaseDetailBody) => boolean) =>
    repairs.filter(f).length
  const stats = report
    ? `<div class="stats">
<div class="stat"><b>${repairs.length}</b><span>수리 기록</span></div>
<div class="stat"><b>${count(GROUPS[0][1])}</b><span>고치는 중</span></div>
<div class="stat"><b>${count(GROUPS[2][1])}</b><span>수리 끝</span></div>
<div class="stat"><b>${esc(won(confirmed))}</b><span>확인된 수리비</span></div>
</div>`
    : ""
  const inspections = [...(report?.inspections ?? [])].sort((a, b) =>
    a.kind === b.kind ? 0 : a.kind === "MOVE_IN" ? -1 : 1,
  )
  const body = report
    ? [
        ...inspections.map((i) => inspectionSection(i, ctx)),
        repairsSection(repairs, ctx),
        report.settlement
          ? settlementSection(report.settlement, repairOf, ctx)
          : "",
      ].join("\n")
    : `<p class="notice">제목·설명·금액을 받지 못해 아래 전체 기록만 보여요. 앱에서 다시 내려받으면 보고서로 볼 수 있어요.</p>`
  const corrections = correctionsSection(record.pendingCorrections ?? [], ctx)
  const log = record.actions.length
    ? `<ol class="tl log">${record.actions.map((a) => logRow(a, ctx, !report)).join("")}</ol>`
    : `<p class="meta">남긴 기록이 없어요.</p>`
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
<div class="cover">
<p class="kicker">홈스탬프 · 우리 집 기록</p>
<h1>${esc(name)}</h1>
${address ? `<p class="addr">${esc(address)}</p>` : ""}
<ul class="facts">
<li><b>나</b>${esc(SIDE[record.mySide] ?? record.mySide)}</li>
${room?.moveInDate ? `<li><b>입주일</b>${esc(date(room.moveInDate))}</li>` : ""}
<li><b>지금</b>${esc(ROOM_STATUS[record.roomStatus] ?? record.roomStatus)}</li>
<li><b>받은 날</b>${esc(when(record.exportedAt))}</li>
</ul>
</div>
${stats}
<div class="bar"><span>이 파일은 인터넷 없이 열려요. 사진은 함께 받은 ‘사진’ 폴더에 있어요.</span><button type="button" onclick="window.print()">인쇄 · PDF로 저장</button></div>
${body}
${corrections}
<section>
<details class="appendix"${report ? "" : " open"}><summary>부록 · 전체 기록 ${record.actions.length}건</summary>
<p class="lead">누가 언제 무엇을 했는지 시간 순서대로 모두 보여요.</p>
${log}
</details>
</section>
<footer>
<p>${esc(record.notice)}</p>
<p>이 파일은 함께 받은 기록.json을 읽기 쉽게 보여 주는 사본이에요. 기준은 기록.json이에요. 사진이 원본 그대로인지는 기록.json의 지문값(SHA-256)으로 확인할 수 있어요.</p>
</footer>
</main>
</body>
</html>
`
}
