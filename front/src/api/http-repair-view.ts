import { soloReasonLabel, type ServerSoloReason } from "@/lib/solo-reason"
import type {
  Ack,
  BurdenLine,
  CauseClaim,
  FactCorrection,
  Money,
  Payment,
  PhotoServerState,
  ProgressNote,
  Proposal,
  Repair,
  RepairMoneyServerState,
  RepairStatus,
  RepairWait,
  Role,
} from "@/data/demo"
import type { CorrectionAction, PaymentAction, RepairAction } from "./actions"
import type { RepairCaseView } from "./repair-cases"
import { seoulDate } from "./http-rooms"
import { type ServerSupplement, supplementsOf } from "./http-supplements"
import { partLabelOf, type RoomPart } from "@/lib/room-parts"
import {
  bySort,
  photoActionsOf,
  photoErased,
  photoSrc,
  type PhotoUrls,
  type ServerPhotoCard,
} from "./http-photo-view"
import { reaskedAtOf } from "@/lib/reask"
export { photoSrc, type PhotoUrls, type ServerPhotoCard }
import { AMOUNT_FIELD, PAID_ON_FIELD } from "@/lib/repair-rules"
import { monthDay } from "@/lib/words"

// 수리 건 상세(GET /api/repair-cases/{id}, 06 4-6)의 서버 모양. 칸 이름은 백엔드 RepairCaseDetail과 같아요.
type ServerSide = "TENANT" | "LANDLORD"
type AckState = "PENDING" | "ACK" | "NEED_MORE" | "DISPUTE" | "UNCONFIRMED"
type CauseBasis = "GUESS" | "SEEN" | "EXPERT" | "HEARD"

interface ServerCauseNote {
  id: string
  side: ServerSide
  text: string
  basis: CauseBasis
  expertName: string | null
  previousId: string | null
  createdAt: string
  response: { answer: AckState; reason: string | null; at: string } | null
  photos: ServerPhotoCard[]
  canRespond: boolean
  previous: ServerCauseNote[]
}

// 진행 상황(06 4-6 progressNotes, REP-6)
interface ServerProgressNote {
  id: string
  side: ServerSide
  text: string
  asksCheck: boolean
  createdAt: string
  photos: ServerPhotoCard[]
  response: { answer: AckState; reason: string | null; at: string } | null
  canRespond: boolean
}

// 고친 내용 하나(06 4-6 `corrections`, 백엔드 RepairCaseDetail.Correction). 도장 뒤 고친 것만 있어요(도장 전은 바로 바뀌어 행이 없음)
type CorrectionStatusBody =
  | "WAITING"
  | "ACCEPTED"
  | "REJECTED"
  | "UNCONFIRMED"
  | "WITHDRAWN"
  | "SUPERSEDED"
  | "CLOSED"
export interface ServerCorrection {
  id: string
  field: string
  newValue: unknown
  newPartName: string | null
  requestedBy: ServerSide
  reason: string | null
  status: CorrectionStatusBody
  answer: AckState
  answerReason: string | null
  answeredAt: string | null
  closedReason: string | null
  createdAt: string
  // [사진 더해서 다시 요청] 때 더한 근거 사진 카드
  photos: ServerPhotoCard[]
  availableActions: string[]
}

// 수리비 칸(06 4-6 money, #545). status 말고는 #545 전 서버에는 없어요(그때는 수리비·지불 버튼을 그리지 않아요)
type PayerKind = "TENANT" | "LANDLORD" | "THIRD_PARTY"
type PayeeKind = "VENDOR" | "COUNTERPART" | "THIRD_PARTY"
type LineKind = "TENANT" | "LANDLORD" | "THIRD_PARTY"
// null인 칸은 응답에서 빠질 수 있어요(?: … | null로 받아요)
export interface ServerPayment {
  id: string
  payer: { kind: PayerKind; label?: string | null }
  payee: { kind: PayeeKind; label?: string | null }
  amount: number
  paidOn: string
  evidenceKind?: string | null
  recordedBySide: ServerSide
  // 금액 응답의 seenVersionNo로 돌려보내는 판 번호
  versionNo: number
  response: "PENDING" | "ACK" | "NEED_MORE" | "DISPUTE"
  confirmedAmount?: number | null
  // 보이는 응답(보류·이견)의 사유와 시각. 응답 전이면 null
  responseReason?: string | null
  respondedAt?: string | null
  createdAt: string
  // 상대가 한 번이라도 금액에 답했는지(도장, #709). 보충으로 응답이 PENDING이 돼도 true로 남아요. true면 고치기가 확인 요청이 돼요
  stamped?: boolean
  // 다음에 보충·다시 요청을 할 수 있는 시각. 한 번도 안 했으면 null(#709)
  nextRerequestAt?: string | null
  // 증빙 사진(단계 EVIDENCE)
  photos?: ServerPhotoCard[]
  // 지불의 고친 내용(수리 건 corrections와 같은 모양, #668). 칸은 amount·paidOn
  corrections?: ServerCorrection[]
  // 이 지불에 남은 보충(남긴 순서, #728)
  supplements?: ServerSupplement[]
  availableActions?: string[]
}
export interface ServerProposalLine {
  kind: LineKind
  thirdPartyLabel?: string | null
  amount: number
}
interface ServerProposalBase {
  proposalId: string
  lines?: ServerProposalLine[]
  noCost?: boolean
  proposedBySide: ServerSide
  proposedAt: string
  disputeReason?: string | null
}
export interface ServerMoney {
  status: string
  confirmedTotal?: number
  payments?: ServerPayment[]
  // 지금 합의. 합의 뒤 바꾸자는 안이면 agreed와 waiting이 함께 와요
  agreed?: ServerProposalBase | null
  previousAgreed?: ServerProposalBase | null
  dispute?: { proposal: ServerProposalBase; reason: string } | null
  // 답을 기다리는 안. 상대 안이면 agree·dispute, 내 안이면 withdraw
  waiting?:
    | (ServerProposalBase & { round?: number; availableActions?: string[] })
    | null
  // agreed·waiting이 둘 다 없을 때만 오는 마지막 안(이견·거둠·금액 바뀜 뒤)
  last?: ServerProposalBase | null
  availableActions?: string[]
}

export interface RepairCaseDetailBody {
  id: string
  roomRecordId: string
  mySide: ServerSide
  registeredBy: ServerSide
  status: "NOT_STARTED" | "IN_PROGRESS" | "CLOSE_WAIT" | "DONE"
  closeRequestedBy: ServerSide | null
  closedBy: "BOTH" | ServerSide | null
  closeObjection: { side: ServerSide; reason: string; at: string } | null
  solo: boolean
  createdAt: string
  // 같은 곳 재발이면 이전 수리 건(REP-5d, #918). 이 칸 전의 서버는 보내지 않아요
  previousCaseId?: string | null
  asOf: string | null
  content: {
    no: number
    roomPartId: string
    partName: string
    title: string
    description: string | null
  }
  // supplements: 하자에 남은 보충(남긴 순서, #728)
  defect: {
    ack: AckState
    nextRerequestAt: string | null
    supplements?: ServerSupplement[]
    // ack가 UNCONFIRMED일 때 미확인 때 서버가 정한 이유(#868). 양쪽이 같은 값이고, 이전 서버는 없어요
    soloReason?: ServerSoloReason | null
  }
  money: ServerMoney
  photos: ServerPhotoCard[]
  causeNotes: ServerCauseNote[]
  progressNotes: ServerProgressNote[]
  // 종료 확인 요청 중 가장 최근 것. 요청이 없었으면 null(06 4-6)
  closeRequest?: ServerCloseRequest | null
  // 내용(부위·제목·설명)의 고친 내용, 만든 순서(06 4-6, REP-7)
  corrections?: ServerCorrection[]
  availableActions: string[]
}

function photosOf(cards: readonly ServerPhotoCard[]) {
  const of = (...stages: string[]) =>
    cards.filter((c) => stages.includes(c.stage)).sort(bySort)
  return { before: of("BEFORE", "EVIDENCE"), after: of("AFTER") }
}
// 수리 전·후 사진을 화면 순번과 서버 사진 ID로 연결해요. 지운 사진에는 행동을 붙이지 않아요.
function photoStateOf(
  { before, after }: ReturnType<typeof photosOf>,
  mySide: ServerSide,
  urls: PhotoUrls,
): Pick<Repair, "serverPhotos" | "hiddenPhotos" | "wrongPhotos"> {
  const live = [
    ...before.map((c, n) => ({ c, n, key: `b:${n}` })),
    ...after.map((c, n) => ({ c, n, key: `a:${n}` })),
  ].filter((x) => !photoErased(x.c, urls))
  const serverPhotos: Record<string, PhotoServerState> = Object.fromEntries(
    live.map(({ c, key }) => [
      key,
      {
        id: c.id,
        mine: c.uploadedBy === mySide,
        availableActions: photoActionsOf(c),
        ...(key.startsWith("a:") && c.markedWrongAt ? { wrong: true } : {}),
        ...(c.redactedFromPhotoId ? { redacted: true } : {}),
      },
    ]),
  )
  const hidden = live.filter((x) => x.c.hiddenOnLink).map((x) => x.key)
  const wrong = live
    .filter((x) => x.key.startsWith("b:") && x.c.markedWrongAt)
    .map((x) => x.n)
  return {
    serverPhotos,
    ...(hidden.length ? { hiddenPhotos: hidden } : {}),
    ...(wrong.length ? { wrongPhotos: wrong } : {}),
  }
}
// 수리 전·후 밖의 기록 사진(원인 설명·진행 상황·고친 내용·지불·지불의 고친 내용)도 서버 사진 ID와 행동으로 연결해요(PHO-5, #970).
// 키는 r:<종류>:<기록 ID>:<순번>이고 '내 사진 관리'에서 지우기에만 써요(링크 숨김·잘못 올림 표시는 수리 전·후 사진만).
// 권한은 서버가 준 availableActions 그대로예요. 지운 사진은 넣지 않아요(기록 안에는 지운 흔적으로 보여요)
export const RECORD_PHOTO_KEY = "r:"
export const isRecordPhotoKey = (key: string) =>
  key.startsWith(RECORD_PHOTO_KEY)
function recordPhotoStateOf(
  b: RepairCaseDetailBody,
  mySide: ServerSide,
  urls: PhotoUrls,
): Record<string, PhotoServerState> {
  const causes = (n: ServerCauseNote): ServerCauseNote[] => [
    n,
    ...n.previous.flatMap(causes),
  ]
  const fixText = (c: ServerCorrection) =>
    [CORRECTION_FIELD[c.field] ?? c.field, c.reason].filter(Boolean).join(" · ")
  const groups: {
    kind: string
    id: string
    name: string
    at: string
    text: string
    cards: readonly ServerPhotoCard[]
  }[] = [
    ...b.causeNotes.flatMap(causes).map((n) => ({
      kind: "cause",
      id: n.id,
      name: "원인 설명",
      at: n.createdAt,
      text: n.text,
      cards: n.photos,
    })),
    ...(b.progressNotes ?? []).map((n) => ({
      kind: "progress",
      id: n.id,
      name: "진행 상황",
      at: n.createdAt,
      text: n.text,
      cards: n.photos,
    })),
    ...(b.corrections ?? []).map((c) => ({
      kind: "correction",
      id: c.id,
      name: "고친 내용",
      at: c.createdAt,
      text: fixText(c),
      cards: c.photos,
    })),
    ...(b.money.payments ?? []).flatMap((p) => [
      {
        kind: "payment",
        id: p.id,
        name: "지불 증빙",
        at: p.createdAt,
        text: `${p.amount.toLocaleString("ko-KR")}원`,
        cards: p.photos ?? [],
      },
      ...(p.corrections ?? []).map((c) => ({
        kind: "payment-correction",
        id: c.id,
        name: "지불 고침",
        at: c.createdAt,
        text: fixText(c),
        cards: c.photos,
      })),
    ]),
  ]
  // 같은 종류의 기록이 같은 날 여럿이면 시각까지 적어 어느 기록의 사진인지 가려요.
  // 번호는 기록 화면에 없고 상대 기록까지 세면 헷갈려 쓰지 않아요(#970 U1)
  const sameDay = (g: (typeof groups)[number]) =>
    groups.filter(
      (o) => o.kind === g.kind && seoulDate(o.at) === seoulDate(g.at),
    ).length > 1
  const when = (g: (typeof groups)[number]) =>
    sameDay(g) ? `${monthDay(g.at)} ${seoulTime(g.at)}` : monthDay(g.at)
  return Object.fromEntries(
    groups.flatMap((g) =>
      [...g.cards]
        .sort(bySort)
        .map((c, n) => ({ c, n }))
        .filter(({ c }) => !photoErased(c, urls))
        .map(({ c, n }): [string, PhotoServerState] => {
          const label = `${g.name} 사진 ${n + 1}`
          const note = [when(g), snippet(g.text)].filter(Boolean).join(" · ")
          return [
            `${RECORD_PHOTO_KEY}${g.kind}:${g.id}:${n}`,
            {
              id: c.id,
              mine: c.uploadedBy === mySide,
              availableActions: photoActionsOf(c),
              ...(c.redactedFromPhotoId ? { redacted: true } : {}),
              src: photoSrc(c, urls),
              label,
              note,
              fullLabel: `${label} (${note})`,
            },
          ]
        }),
    ),
  )
}
// 기록 글 앞부분(사진 아래 보조 줄). 길면 줄여요
const SNIPPET = 16
const snippet = (text: string) => {
  const t = text.replace(/\s+/g, " ").trim()
  return t.length > SNIPPET ? `${t.slice(0, SNIPPET)}…` : t
}
// 한국 시각 24시간("17:05")
const seoulTime = (iso: string) =>
  new Date(iso).toLocaleTimeString("en-GB", {
    timeZone: "Asia/Seoul",
    hour: "2-digit",
    minute: "2-digit",
  })
// 상세 응답에서 주소를 받을 사진 ID(지운 사진은 주소를 받지 않아요). 같은 사진이 여러 곳에 보여도 한 번만 보내요(view-urls는 같은 ID를 거절, #371 리뷰)
export const photoIdsOf = (b: RepairCaseDetailBody) => [
  ...new Set(
    [
      ...b.photos,
      ...b.causeNotes.flatMap(function all(n): ServerPhotoCard[] {
        return [...n.photos, ...n.previous.flatMap(all)]
      }),
      ...(b.progressNotes ?? []).flatMap((n) => n.photos),
      ...(b.corrections ?? []).flatMap((c) => c.photos),
      ...(b.money.payments ?? []).flatMap((p) => [
        ...(p.photos ?? []),
        ...(p.corrections ?? []).flatMap((c) => c.photos),
      ]),
    ]
      .filter((c) => !c.erased)
      .map((c) => c.id),
  ),
]

const toRole = (s: ServerSide): Role => (s === "TENANT" ? "임차인" : "임대인")
const otherRole = (s: ServerSide): Role =>
  s === "TENANT" ? "임대인" : "임차인"

const ACK: Record<AckState, Ack> = {
  PENDING: "확인 대기",
  ACK: "확인됨",
  NEED_MORE: "보충 요청",
  DISPUTE: "이견",
  UNCONFIRMED: "상대 미확인",
}

// 수리비 상태(백엔드 MoneyStatus). 모르는 값이면 미정으로 둬요
const MONEY: Record<string, Money> = {
  UNDECIDED: "미정",
  PENDING: "합의 대기",
  AGREED: "합의됨",
  DISPUTE: "이견",
  NO_COST: "비용 없음",
}

const only = <A extends string>(
  list: readonly A[],
  names?: readonly string[],
) =>
  (names ?? []).filter((n): n is A => (list as readonly string[]).includes(n))

// 지불의 낸 사람·받는 사람(06 4-6 payments) → 화면 값. 받는 사람의 상대 당사자(COUNTERPART)는 낸 사람의 상대예요
// (제3자가 낸 돈이면 기록한 측의 상대로 봐요)
function payerOf(p: ServerPayment): NonNullable<Payment["payer"]> {
  if (p.payer.kind === "THIRD_PARTY") return "제3자"
  return toRole(p.payer.kind)
}
function payeeOf(p: ServerPayment): NonNullable<Payment["payee"]> {
  if (p.payee.kind === "VENDOR") return "업체"
  if (p.payee.kind === "THIRD_PARTY") return "제3자"
  return p.payer.kind === "THIRD_PARTY"
    ? otherRole(p.recordedBySide)
    : otherRole(p.payer.kind)
}
// 지불의 금액 응답(보류·이견). 사유·시각은 보이는 응답의 값이에요(MONEY-2)
const PAYMENT_DISPUTE: Partial<
  Record<ServerPayment["response"], "보류" | "이견">
> = { NEED_MORE: "보류", DISPUTE: "이견" }
function paymentsOf(
  list: readonly ServerPayment[],
  urls: PhotoUrls,
): Payment[] {
  return list.map((p) => {
    const kind = PAYMENT_DISPUTE[p.response]
    return {
      id: p.id,
      by: toRole(p.recordedBySide),
      payer: payerOf(p),
      payee: payeeOf(p),
      ...(p.payer.label ? { payerLabel: p.payer.label } : {}),
      ...(p.payee.label ? { payeeLabel: p.payee.label } : {}),
      amount: p.amount,
      confirmed: p.response === "ACK",
      version: p.versionNo,
      paidOn: p.paidOn,
      at: p.createdAt,
      ...(p.evidenceKind ? { evidence: p.evidenceKind } : {}),
      photos: [...(p.photos ?? [])].sort(bySort).map((c) => photoSrc(c, urls)),
      ...(kind
        ? {
            disputes: [
              {
                by: otherRole(p.recordedBySide),
                reason: p.responseReason ?? "",
                at: p.respondedAt ? seoulDate(p.respondedAt) : "",
                kind,
              },
            ],
          }
        : {}),
      corrections: fixesOf(
        p.corrections ?? [],
        { amount: String(p.amount), paidOn: p.paidOn },
        urls,
      ),
      supplements: supplementsOf(p.supplements),
      ...(p.stamped === undefined ? {} : { stamped: p.stamped }),
      ...(p.nextRerequestAt
        ? { reaskedAt: reaskedAtOf(p.nextRerequestAt) }
        : {}),
      availableActions: only<PaymentAction>(
        ["respond", "supplement", "corrections"],
        p.availableActions,
      ),
    }
  })
}

// 부담 안의 줄(06 4-6 lines) → 화면의 줄(금액만, 비율 없음)
const LINE_SIDE: Record<LineKind, BurdenLine["side"]> = {
  TENANT: "임차인",
  LANDLORD: "임대인",
  THIRD_PARTY: "제3자",
}
function proposalOf(
  p: ServerProposalBase,
  status: Money,
  round?: number,
): Proposal {
  const lines: BurdenLine[] = p.noCost
    ? []
    : (p.lines ?? []).map((l) => ({
        side: LINE_SIDE[l.kind] ?? "제3자",
        ...(l.thirdPartyLabel ? { label: l.thirdPartyLabel } : {}),
        amount: l.amount,
      }))
  const paying = lines.filter((l) => l.amount > 0)
  const one = paying.length === 1 ? paying[0].side : undefined
  return {
    by: toRole(p.proposedBySide),
    // 화면 날짜는 한국 날짜로만(F-7: UTC 원문이 보이던 것)
    at: recordDate(p.proposedAt),
    lines,
    amount: lines.reduce((s, l) => s + l.amount, 0),
    payer: one && one !== "제3자" ? one : "나눠서",
    status: p.noCost && status === "합의됨" ? "비용 없음" : status,
    ...(round ? { round } : {}),
    ...(p.disputeReason
      ? { disputeReason: p.disputeReason, disputeBy: toRole(p.proposedBySide) }
      : {}),
  }
}
// 수리비 칸 → 화면의 지금 안(proposal)·바꾸자는 안(changeProposal)·지불·서버 버튼.
// 합의와 기다리는 안이 함께 오면 "지금 합의 · 바꾸자는 안"이에요. 둘 다 없으면 마지막 안을 돈 상태 그대로 보여요.
// #545 전 서버(payments·availableActions 없음)면 아무것도 붙이지 않아요(버튼 없음)
function moneyOf(
  m: ServerMoney,
  urls: PhotoUrls,
): Pick<
  Repair,
  "proposal" | "changeProposal" | "proposalHistory" | "payments" | "moneyServer"
> {
  if (!m.availableActions) return {}
  const status = MONEY[m.status] ?? "미정"
  const agreed = m.agreed
    ? proposalOf(m.agreed, m.agreed.noCost ? "비용 없음" : "합의됨")
    : undefined
  const waiting = m.waiting
    ? proposalOf(m.waiting, agreed ? "합의 대기" : status, m.waiting.round)
    : undefined
  // 마지막 안은 이견이면 그 안을 지금 안처럼 보여요. 미정(거둠·금액 바뀜 뒤)이면 지금 안은 없고 이전 제안으로만 보여요.
  // 거둠인지 금액이 바뀌어 닫혔는지 응답으로 가를 수 없어 "닫힘"으로 보여요(누가 거둔 것처럼 보이지 않게)
  const last = m.last ? proposalOf(m.last, status) : undefined
  const lastShown = last && status !== "미정" ? last : undefined
  const moneyServer: RepairMoneyServerState = {
    actions: only(["payments", "proposals"], m.availableActions),
    ...(m.waiting ? { proposalId: m.waiting.proposalId } : {}),
    proposalActions: only(
      ["agree", "dispute", "withdraw"],
      m.waiting?.availableActions,
    ),
    confirmedTotal: m.confirmedTotal ?? 0,
  }
  const dispute = m.dispute
    ? {
        ...proposalOf(m.dispute.proposal, "이견"),
        disputeBy: otherRole(m.dispute.proposal.proposedBySide),
        disputeReason: m.dispute.reason,
      }
    : undefined
  const proposal = agreed ?? waiting ?? dispute ?? lastShown
  const proposalHistory = [
    ...(m.previousAgreed
      ? [
          {
            ...proposalOf(m.previousAgreed, "합의됨"),
            closed: true,
            closedReason: "전체 금액이 바뀌어 합의가 풀렸어요",
          },
        ]
      : []),
    ...(dispute && proposal !== dispute ? [dispute] : []),
    ...(last && !lastShown && !dispute ? [{ ...last, closed: true }] : []),
  ]
  return {
    ...(proposal ? { proposal } : {}),
    ...(proposalHistory.length ? { proposalHistory } : {}),
    ...(agreed && waiting ? { changeProposal: waiting } : {}),
    payments: paymentsOf(m.payments ?? [], urls),
    moneyServer,
  }
}

// 열린 응답 요청 하나(06 4-6 목록 waiting, 백엔드 RepairCaseList.Waiting). 금액 확인은 서버가 빼서 오지 않아요
interface ServerWaiting {
  kind: string
  answeringSide: ServerSide
  status: "WAITING" | "UNCONFIRMED"
  dueAt: string | null
  soloReason: ServerSoloReason | null
}
interface ServerCloseRequest {
  status: "WAITING" | "ANSWERED" | "UNCONFIRMED" | "WITHDRAWN" | "CLOSED"
  dueAt: string | null
  soloReason: ServerSoloReason | null
}

// 요청 종류의 화면 이름('내 차례 · ○○'). lib/turn의 상태로 세는 이름과 같은 글자예요
const WAIT_KIND: Record<string, string> = {
  DEFECT_CONFIRM: "하자 확인",
  CLOSE_CONFIRM: "종료 확인",
  SITUATION_CHECK: "바뀐 상황 확인",
  PROGRESS_CHECK: "진행 상황 답하기",
  CORRECTION_CONFIRM: "고친 내용 확인",
  PROPOSAL: "비용 제안 응답",
}

// 확인 없음의 이유(03 4장 "'확인 없음' 화면 표시"). 상세·알림과 같은 말이에요(lib/solo-reason)
const soloText = (r: ServerSoloReason | null) => soloReasonLabel(r)

function waitOf(w: ServerWaiting): RepairWait {
  const unconfirmed = w.status === "UNCONFIRMED"
  return {
    // 모르는 종류가 와도 화면이 깨지지 않게 일반 이름으로 보여요
    kind: WAIT_KIND[w.kind] ?? "확인 요청",
    by: toRole(w.answeringSide),
    unconfirmed,
    ...(!unconfirmed && w.dueAt ? { dueAt: w.dueAt } : {}),
    ...(unconfirmed && soloText(w.soloReason)
      ? { reason: soloText(w.soloReason) }
      : {}),
  }
}

// 호실의 수리 건 목록(GET /api/rooms/{id}/repair-cases, 06 4-6)의 서버 모양. 칸 이름은 백엔드 RepairCaseList와 같아요.
// waiting은 두 측의 열린 응답 요청이 연 시각 순으로 와요. 공유를 그만둔 뒤(asOf 있음)에는 빈 목록이에요
export interface RepairCaseListItemBody {
  id: string
  registeredBy: ServerSide
  createdAt: string
  // roomPartId: 보이는 판의 부위(상세와 같은 값, #916). 이 칸 전의 서버는 보내지 않아요
  content: { no: number; roomPartId?: string; partName: string; title: string }
  status: RepairCaseDetailBody["status"]
  lastActionAt: string
  closeRequestedBy: ServerSide | null
  closedBy: RepairCaseDetailBody["closedBy"]
  defect: { ack: AckState }
  money: { status: string }
  waiting: ServerWaiting[]
  // 목록 썸네일로 쓸 대표 사진(상세 photos 중 지우지 않은 첫 장). 사진이 없으면 null(06 4-6)
  coverPhotoId?: string | null
}
export interface RepairCasePageBody {
  asOf: string | null
  mySide: ServerSide
  items: RepairCaseListItemBody[]
  nextCursor: string | null
}

// 화면은 시작 전을 하자 인정에 따라 "확인 전"/"확인 완료"로 나눠 보여요. 종료 확인 대기는 "처리 중" + 요청한 측(closeBy)이에요.
function statusOf(b: {
  status: RepairCaseDetailBody["status"]
  defect: { ack: AckState }
}): RepairStatus {
  if (b.status === "DONE") return "처리 완료"
  if (b.status === "NOT_STARTED")
    return b.defect.ack === "ACK" ? "확인 완료" : "확인 전"
  return "처리 중"
}

// 근거 종류의 화면 이름(features/repair/cause-notes.tsx의 고르기와 같은 글자)
export const CAUSE_BASIS_LABEL: Record<CauseBasis, string> = {
  GUESS: "내 추측",
  SEEN: "직접 봤어요",
  EXPERT: "업체·전문가 소견",
  HEARD: "다른 사람에게 들었어요",
}

export function causeBasisCode(label: string): CauseBasis {
  const found = (Object.keys(CAUSE_BASIS_LABEL) as CauseBasis[]).find(
    (k) => CAUSE_BASIS_LABEL[k] === label,
  )
  if (!found) throw new Error(`모르는 근거 종류예요: ${label}`)
  return found
}

// 서버 날짜(UTC ISO)를 화면의 기록 날짜 글자("2026.11.04", 한국 시간)로
export const recordDate = (iso: string) => seoulDate(iso).replaceAll("-", ".")

// 원인 설명: 측마다 지금 설명 하나 + 고치기 전 설명(previous). 화면은 이전 설명을 supersededBy로 접어 보여요.
function causesOf(
  notes: ServerCauseNote[],
  urls: PhotoUrls = new Map(),
): CauseClaim[] {
  const one = (n: ServerCauseNote, supersededBy?: string): CauseClaim => ({
    id: n.id,
    by: toRole(n.side),
    basis: CAUSE_BASIS_LABEL[n.basis],
    text: n.text,
    at: n.createdAt,
    responses: n.response
      ? [
          {
            by: otherRole(n.side),
            agree: n.response.answer === "ACK",
            reason: n.response.reason ?? "",
            at: n.response.at,
          },
        ]
      : [],
    company: n.expertName ?? undefined,
    supersededBy,
    supersedes: n.previousId ?? undefined,
    canRespond: n.canRespond,
    ...(n.photos.length
      ? { photos: [...n.photos].sort(bySort).map((c) => photoSrc(c, urls)) }
      : {}),
  })
  return notes.flatMap((n) => [one(n), ...n.previous.map((p) => one(p, n.id))])
}

const PROGRESS_ANSWER: Partial<
  Record<AckState, NonNullable<ProgressNote["response"]>["answer"]>
> = { ACK: "맞아요", NEED_MORE: "보류", DISPUTE: "이견" }
// 진행 상황: 남긴 순서. 답은 진행 상황을 남긴 측의 상대가 해요
function progressNotesOf(
  notes: readonly ServerProgressNote[] = [],
  urls: PhotoUrls = new Map(),
) {
  return notes.map((n): ProgressNote => {
    const answer = n.response ? PROGRESS_ANSWER[n.response.answer] : undefined
    return {
      id: n.id,
      by: toRole(n.side),
      text: n.text,
      asksCheck: n.asksCheck,
      at: n.createdAt,
      photos: [...n.photos].sort(bySort).map((c) => photoSrc(c, urls)),
      ...(n.response && answer
        ? {
            response: {
              by: otherRole(n.side),
              answer,
              reason: n.response.reason ?? "",
              at: n.response.at,
            },
          }
        : {}),
      canRespond: n.canRespond,
    }
  })
}

// 고친 내용의 칸 이름(서버 → 화면의 칸 글자, lib/repair-rules의 고치기와 같음)
const CORRECTION_FIELD: Record<string, string> = {
  title: "제목",
  description: "설명",
  roomPartId: "부위",
  // 지불(#668)
  amount: AMOUNT_FIELD,
  paidOn: PAID_ON_FIELD,
}
// 처리 상태(03 G). 미확인도 아직 답할 수 있어 확인 대기로 보여요. 닫힘은 처리 완료(양측)·공유 중단·정산 완료·초대 거절로 생겨요
const CORRECTION_STATUS: Record<
  CorrectionStatusBody,
  FactCorrection["status"]
> = {
  WAITING: "확인 대기",
  UNCONFIRMED: "확인 대기",
  ACCEPTED: "반영",
  REJECTED: "거절",
  WITHDRAWN: "철회",
  SUPERSEDED: "대체됨",
  CLOSED: "처리 완료로 닫힘",
}
const CORRECTION_ACTIONS: readonly CorrectionAction[] = [
  "respond",
  "resubmit",
  "withdraw",
]
// 화면 모델에 서버가 준 버튼(availableActions)을 함께 둬요. http-available-actions의 correction이 이 값을 꺼내요
export type ServerFactCorrection = FactCorrection<string> & {
  availableActions: CorrectionAction[]
}
// 서버는 고친 내용의 새 값만 줘요. 이전 값(from)은 같은 칸에서 그전에 확인된 고친 내용의 새 값이고,
// 그런 것이 없으면 지금 보이는 모습의 값이에요. 같은 칸이 이미 확인돼 처음 모습을 알 수 없으면 "처음 확인한 모습"이라고 적어요.
export const FIRST_STAMPED = "처음 확인한 모습"
// 수리 건 내용과 지불이 함께 써요. shown은 칸마다 지금 보이는 값이에요
export function fixesOf(
  list: readonly ServerCorrection[],
  shown: Record<string, string>,
  urls: PhotoUrls,
): ServerFactCorrection[] {
  const valueOf = (c: ServerCorrection) =>
    c.field === "roomPartId"
      ? (c.newPartName ?? "")
      : c.newValue == null
        ? ""
        : String(c.newValue)
  const everAccepted = new Set(
    list.filter((c) => c.status === "ACCEPTED").map((c) => c.field),
  )
  const lastAccepted = new Map<string, string>()
  return list.map((c) => {
    const from =
      lastAccepted.get(c.field) ??
      (everAccepted.has(c.field) ? FIRST_STAMPED : (shown[c.field] ?? ""))
    const to = valueOf(c)
    if (c.status === "ACCEPTED") lastAccepted.set(c.field, to)
    const answered = c.status === "ACCEPTED" || c.status === "REJECTED"
    return {
      id: c.id,
      by: toRole(c.requestedBy),
      field: CORRECTION_FIELD[c.field] ?? c.field,
      from,
      to,
      ...(c.field === "roomPartId" && typeof c.newValue === "string"
        ? { toPartId: c.newValue }
        : {}),
      reason: c.reason ?? "",
      at: c.createdAt,
      status: CORRECTION_STATUS[c.status],
      mode: "상대 확인",
      ...(answered
        ? {
            decidedBy: otherRole(c.requestedBy),
            ...(c.answeredAt ? { decidedAt: c.answeredAt } : {}),
          }
        : {}),
      ...(c.answer === "NEED_MORE"
        ? { answerKind: "보류" as const }
        : c.answer === "DISPUTE"
          ? { answerKind: "이견" as const }
          : {}),
      ...(c.answerReason ? { rejectReason: c.answerReason } : {}),
      ...(c.photos.length
        ? {
            evidencePhotos: [...c.photos]
              .sort(bySort)
              .map((p) => photoSrc(p, urls)),
          }
        : {}),
      availableActions: c.availableActions.filter((a): a is CorrectionAction =>
        (CORRECTION_ACTIONS as readonly string[]).includes(a),
      ),
    }
  })
}

// 서버가 주는 행동 이름은 API 끝 단어와 같아요(06 4-0). 화면에 그 행동이 없는 것(진행 상황 묻기·남기기 등)은 아직 버튼이 없어 빼요.
const SCREEN_ACTIONS: readonly RepairAction[] = [
  "respond",
  "supplement",
  "start",
  "request-close",
  "confirm-close",
  "not-yet",
  "close-alone",
  "cause-notes",
  "ask-progress",
  "progress-notes",
  "corrections",
  // 사진 추가(REP-7g, POST /api/repair-cases/{id}/photos). 수리 상세 사진 도구 바의 [수리 후 사진 추가]·[사진 추가]와
  // 수리 후 사진 권장 안내가 이 행동을 봐요. 빠져 있어 서버 호실에서 수리 후 사진을 올릴 길이 없었어요
  "photos",
  // 같은 곳 재발 · 새 수리 건(REP-5d, #918). 처리 완료(양측) 건에서 서버가 하자 등록과 같은 판단으로 줘요
  "recur",
]

// 서버에서만 받는 수리 건을 상세로 열 때, 응답이 오기 전 화면에 넘기는 빈 값(화면은 응답 전에는 그리지 않아요)
export function repairStub(id: string, roomId: string): Repair {
  return {
    id,
    roomId,
    title: "",
    zone: "",
    description: "",
    status: "확인 전",
    ack: "확인 대기",
    author: "임차인",
    photos: [],
    art: "",
    date: "",
  }
}

// 목록 줄과 상세가 같이 가진 칸(칸 이름이 같아요, 06 4-6) → 화면 모델
function repairBase(
  b: RepairCaseListItemBody | RepairCaseDetailBody,
  roomId: string,
): Repair {
  return {
    id: b.id,
    roomId,
    title: b.content.title,
    zone: b.content.partName,
    description: "",
    status: statusOf(b),
    ack: ACK[b.defect.ack],
    moneyStatus: MONEY[b.money.status] ?? "미정",
    author: toRole(b.registeredBy),
    // 목록은 repairFromListItem이 대표 사진 한 장을, 상세는 repairFromDetail이 사진 카드와 받은 주소로 채워요(#366)
    photos: [],
    art: "",
    date: recordDate(b.createdAt),
    createdAt: b.createdAt,
    version: b.content.no,
    closeBy:
      b.status === "CLOSE_WAIT" && b.closeRequestedBy
        ? toRole(b.closeRequestedBy)
        : undefined,
    soloClosed:
      b.status === "DONE" && b.closedBy && b.closedBy !== "BOTH"
        ? toRole(b.closedBy)
        : undefined,
  }
}

// 목록 한 줄 → 화면 모델. 설명·원인 설명은 목록에 없어 상세에서 받아요.
// 사진은 대표 사진 한 장만(coverPhotoId), urls는 그 썸네일 주소예요(http-repair-cases가 view-urls로 받아 넘겨요)
// parts: 호실 부위 목록. 상세처럼 부위 ID로 "구역 · 부위"를 찾아요(평면도·목록 이름표, #916).
// 이름으로 구역을 추정하지 않아요(같은 이름이 여러 구역에 있어요). 목록·ID가 없거나 못 찾으면 서버의 partName 그대로예요
export function repairFromListItem(
  b: RepairCaseListItemBody,
  roomId: string,
  urls: PhotoUrls = new Map(),
  parts?: readonly RoomPart[],
): Repair {
  const cover = b.coverPhotoId ? urls.get(b.coverPhotoId) : undefined
  return {
    ...repairBase(b, roomId),
    ...(b.content.roomPartId
      ? {
          roomPartId: b.content.roomPartId,
          zone: partLabelOf(parts, b.content.roomPartId, b.content.partName),
        }
      : {}),
    photos: typeof cover === "string" ? [cover] : [],
    lastActionAt: b.lastActionAt,
    waiting: (b.waiting ?? []).map(waitOf),
  }
}

// 상세 → 화면 모델. 부위 ID로 구역·이름을 찾고, 목록에 없으면 서버의 partName을 써요.
// urls: 사진 썸네일 주소(http-repair-cases가 view-urls로 받아 넘겨요).
// 수리 전·후 사진 상태에 기록 사진(r:…)을 더해요. 키가 겹치지 않아요
const withRecordPhotos = (
  state: ReturnType<typeof photoStateOf>,
  record: Record<string, PhotoServerState>,
) => ({ ...state, serverPhotos: { ...state.serverPhotos, ...record } })
export function repairFromDetail(
  b: RepairCaseDetailBody,
  urls: PhotoUrls = new Map(),
  parts?: readonly RoomPart[],
): RepairCaseView {
  const cards = photosOf(b.photos)
  const photos = {
    before: cards.before.map((c) => photoSrc(c, urls)),
    after: cards.after.map((c) => photoSrc(c, urls)),
  }
  const zone = partLabelOf(parts, b.content.roomPartId, b.content.partName)
  const repair: Repair = {
    ...repairBase(b, b.roomRecordId),
    roomPartId: b.content.roomPartId,
    zone,
    ...(b.previousCaseId ? { recurrenceOf: b.previousCaseId } : {}),
    ...(b.asOf ? { asOf: b.asOf } : {}),
    description: b.content.description ?? "",
    supplements: supplementsOf(b.defect.supplements),
    ...(b.defect.soloReason ? { ackSoloReason: b.defect.soloReason } : {}),
    ...(b.defect.nextRerequestAt
      ? { reaskedAt: reaskedAtOf(b.defect.nextRerequestAt) }
      : {}),
    causes: causesOf(b.causeNotes, urls),
    corrections: fixesOf(
      b.corrections ?? [],
      {
        title: b.content.title,
        description: b.content.description ?? "",
        roomPartId: zone,
      },
      urls,
    ),
    progressNotes: progressNotesOf(b.progressNotes, urls),
    ...moneyOf(b.money, urls),
    photos: photos.before,
    ...withRecordPhotos(
      photoStateOf(cards, b.mySide, urls),
      recordPhotoStateOf(b, b.mySide, urls),
    ),
    ...(photos.after.length ? { afterPhotos: photos.after } : {}),
    // 종료 확인 대기에서 상대가 기한 안에 답하지 않았으면 "확인 없음(날짜부터) · 이유"(03 4장)
    ...(b.status === "CLOSE_WAIT" && b.closeRequest?.status === "UNCONFIRMED"
      ? {
          closeUnconfirmed: {
            ...(b.closeRequest.dueAt ? { since: b.closeRequest.dueAt } : {}),
            ...(soloText(b.closeRequest.soloReason)
              ? { reason: soloText(b.closeRequest.soloReason) }
              : {}),
          },
        }
      : {}),
    ...(b.closeObjection
      ? {
          closeObjection: {
            by: toRole(b.closeObjection.side),
            reason: b.closeObjection.reason,
            at: b.closeObjection.at,
          },
        }
      : {}),
  }
  const availableActions = b.availableActions.filter((a): a is RepairAction =>
    (SCREEN_ACTIONS as readonly string[]).includes(a),
  )
  return { repair, availableActions }
}
