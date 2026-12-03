import type {
  AmountOffer,
  Money,
  Role,
  Settlement,
  SettlementServerState,
  Transfer,
} from "@/data/demo"
import type {
  SettlementAction,
  SettlementItemAction,
  TransferAction,
} from "./actions"
import { endpoints } from "./endpoints"
import type { HttpRequest } from "./http-client"
import { receiverOf } from "@/lib/settlement-rules"
import { fixesOf, type ServerCorrection } from "./http-repair-view"

// 정산 상세(GET /api/settlements/{id}, GET /api/rooms/{id}/settlement, 06 4-8)의 서버 모양. 칸 이름은 백엔드 응답과 같아요.
// 정산 머리·보증금(#516)·정산 항목(#523)·송금, 수리 건 후보와 세 칸 계산(#487)을 받아요
type ServerSide = "TENANT" | "LANDLORD"
type TransferDirection = "REFUND" | "EXTRA"
// 정산 항목 방향(05 proposal_line.kind 중 정산에 쓰는 둘): 보증금에서 빼는 것(DEDUCT) / 더하는 것(ADD)
export type ItemDirection = "DEDUCT" | "ADD"
export const itemDirectionOf = (d: Settlement["direction"]): ItemDirection =>
  d === "차감" ? "DEDUCT" : "ADD"

export interface SettlementItemTermsBody {
  direction: ItemDirection | string
  amount: number
  reason: string | null
}
// 정산 항목 하나(SET-2). agreed: 지금 합의, waiting: 답을 기다리는 안(빼기 안이면 exclude), last: 둘 다 없을 때 마지막 안
export interface SettlementItemBody {
  id: string
  source: "REPAIR" | "MANUAL"
  repairCaseId: string | null
  category: string | null
  status: "PENDING" | "AGREED" | "DISPUTE" | "EXCLUDED"
  createdAt: string
  agreed: SettlementItemTermsBody | null
  waiting: {
    proposalId: string
    exclude: boolean
    terms: SettlementItemTermsBody
    proposedBySide: ServerSide
    proposedAt: string
    disputeReason?: string | null
    availableActions: string[]
  } | null
  last: {
    proposalId: string
    exclude: boolean
    terms: SettlementItemTermsBody
    proposedBySide: ServerSide
    proposedAt: string
    disputeReason?: string | null
  } | null
  availableActions: string[]
}
// 보증금(SET-1): 둘 다 확인한 금액과 답을 기다리는 금액
export interface SettlementDepositBody {
  agreedAmount: number | null
  waiting: {
    proposalId: string
    amount: number
    proposedBySide: ServerSide
    proposedAt: string
    availableActions: string[]
  } | null
}

// 송금의 고친 내용 하나(백엔드 CorrectionView, 06 4-8). 수리 건 상세의 고친 내용과 달리 사진·부위 이름이 없고 고친 측 칸 이름이
// requestedBySide예요. 고친 내용마다의 행동(availableActions)은 지금 서버가 주지 않아서, 오면 그대로 쓰고 없으면 버튼을 그리지 않아요
export interface SettlementCorrectionBody {
  id: string
  field: string
  newValue: unknown
  requestedBySide: ServerSide
  reason: string | null
  status: ServerCorrection["status"]
  answer: ServerCorrection["answer"]
  answerReason: string | null
  answeredAt: string | null
  closedReason: string | null
  createdAt: string
  // 응답 이력(오래된 것부터). 화면은 아직 쓰지 않아요
  responses?: unknown[]
  availableActions?: string[]
}

// 송금 하나(SET-4). 고친 내용(corrections)은 수리 지불의 고친 내용과 같은 화면 모양으로 옮겨요
export interface SettlementTransferBody {
  id: string
  direction: TransferDirection
  recordedBySide: ServerSide
  amount: number
  paidOn: string
  versionNo: number
  response: "PENDING" | "ACK" | "NEED_MORE" | "DISPUTE"
  confirmedAmount: number | null
  sameAsTransferId: string | null
  receiptConfirmedAt: string | null
  createdAt: string
  corrections?: SettlementCorrectionBody[]
  availableActions: string[]
}

// 수리 건 후보(SET-2a): 아직 넣지 않은, 두 당사자 사이에 오갈 금액. ADD는 집주인 → 세입자, DEDUCT는 세입자 → 집주인
export interface SettlementCandidateBody {
  repairCaseId: string
  direction: ItemDirection
  amount: number
}
// 세 칸과 계산(SET-3a). 칸은 items의 항목 ID예요. 계산 금액은 보증금 확인 전이면 null이고 참고값이 따로 와요(SET-1a)
export interface SettlementSheetBody {
  agreedItemIds: string[]
  pendingItemIds: string[]
  undecidedRepairCaseIds: string[]
  disputeItemIds: string[]
  calculatedAmount: number | null
  referenceAmount: number | null
  openDeduct: number
  openAdd: number
}

export interface SettlementDetailBody {
  id: string
  roomRecordId: string
  mySide: ServerSide
  depositStatus: SettlementServerState["depositStatus"]
  // 옛 응답(#516·#523 전)에는 없어요
  deposit?: SettlementDepositBody | null
  items?: SettlementItemBody[]
  // 옛 응답(#487 전)에는 없어요
  candidates?: SettlementCandidateBody[]
  sheet?: SettlementSheetBody | null
  // 정산 모습 번호(05 settlement.snapshot_no). 끝내기 확인 때 seenVersionNo로 돌려보내요(SET-5e)
  snapshotNo: number
  createdAt: string
  // 내가 아직 답하지 않은 확인 요청 수(SET-5g, 끝내기 확인 화면용)
  unansweredForMe: number
  // 지금 열린(기다림·미확인) 정산 끝내기 요청을 보낸 측. 없으면 null
  finishRequestedBy: ServerSide | null
  availableActions: string[]
  transfers: SettlementTransferBody[]
  // 상대가 확인한 반환·추가 송금 합계(같은 송금으로 묶인 건 한 번)
  confirmedRefund: number
  confirmedExtra: number
}

// 서버가 주는 행동 이름은 API 끝 단어와 같아요(06 4-0). 화면에 버튼이 있고 주소를 연결한 것만 남겨요.
const SETTLEMENT_ACTIONS: readonly SettlementAction[] = [
  "deposit-proposals",
  "items",
  "transfers",
  "finish",
  "finish-confirm",
  "finish-not-yet",
  "finish-alone",
]
const TRANSFER_ACTIONS: readonly TransferAction[] = ["respond", "corrections"]
const only = <A extends string>(list: readonly A[], names: readonly string[]) =>
  names.filter((n): n is A => (list as readonly string[]).includes(n))

const toRole = (s: ServerSide): Role => (s === "TENANT" ? "임차인" : "임대인")

// 보증금의 답 기다리는 금액 → 화면의 보증금 안. 서버 보증금 안에는 사유가 없어요(06 4-8 deposit-proposals 본문 {amount, seenProposalId})
const depositOfferOf = (b: SettlementDetailBody): AmountOffer | null => {
  const w = b.deposit?.waiting
  if (!w) return null
  return {
    id: w.proposalId,
    by: toRole(w.proposedBySide),
    amount: w.amount,
    reason: "",
    round: 1,
    status: b.depositStatus === "DISPUTE" ? "이견" : "합의 대기",
    at: w.proposedAt,
  }
}
// 보증금의 기다리는 금액에 할 수 있는 답(agree·dispute) → 정산 행동 이름(deposit-agree·deposit-dispute)
const depositAnswers = (b: SettlementDetailBody): SettlementAction[] => {
  const names = b.deposit?.waiting?.availableActions ?? []
  const out: SettlementAction[] = []
  if (names.includes("agree")) out.push("deposit-agree")
  if (names.includes("dispute")) out.push("deposit-dispute")
  return out
}

const ITEM_STATUS: Record<SettlementItemBody["status"], Money> = {
  PENDING: "합의 대기",
  AGREED: "합의됨",
  DISPUTE: "이견",
  EXCLUDED: "합의됨",
}
const directionOf = (d: string): Settlement["direction"] =>
  d === "ADD" ? "가산" : "차감"
const signedText = (t: SettlementItemTermsBody) =>
  `${t.direction === "ADD" ? "+" : "−"}${t.amount.toLocaleString("ko-KR")}원`

// 항목의 행동: 항목 자체(빼기·바꾸기) + 기다리는 안의 답(동의·이견·거두기). 빼기 안이면 빼기 쪽 이름으로 바꿔요
const itemActionsOf = (b: SettlementItemBody): string[] => {
  const own = only<SettlementItemAction>(
    ["exclude", "proposals"],
    b.availableActions,
  )
  const answers = only<SettlementItemAction>(
    ["agree", "dispute", "withdraw"],
    b.waiting?.availableActions ?? [],
  )
  return [
    ...own,
    ...(b.waiting?.exclude
      ? answers.map((a) => `exclude-${a}` as SettlementItemAction)
      : answers),
  ]
}

// 정산 항목 → 화면의 정산 항목. 금액·방향·사유는 지금 합의가 있으면 그 값을, 없으면 기다리는 안(빼기 안이 아닌)·마지막 안의 값을 보여요.
// 합의 뒤 바꾸자는 안이 기다리면 합의 금액은 그대로 두고 그 안을 proposalReason에 따로 적어요(합의 칸이 바뀐 금액처럼 보이지 않게)
export const settlementItemFromBody = (
  roomId: string,
  b: SettlementItemBody,
  mySide: ServerSide,
): Settlement => {
  const proposing = b.waiting && !b.waiting.exclude ? b.waiting : null
  const terms = b.agreed ??
    proposing?.terms ??
    b.last?.terms ?? { direction: "DEDUCT", amount: 0, reason: "" }
  // 합의된 항목은 waiting·last가 비어 와서 제안한 측을 몰라요. 내 쪽으로 지어내 보이지 않게 표시해 둬요(F-18)
  const proposer = b.waiting?.proposedBySide ?? b.last?.proposedBySide
  const by = proposer ?? mySide
  const change = b.agreed && proposing ? proposing : null
  return {
    id: b.id,
    roomId,
    title:
      b.category ||
      (b.source === "REPAIR" ? "수리 건에서 온 항목" : "정산 항목"),
    amount: terms.amount,
    direction: directionOf(terms.direction),
    status: ITEM_STATUS[b.status] ?? "합의 대기",
    by: toRole(by),
    ...(proposer ? {} : { proposerUnknown: true }),
    reason: terms.reason ?? "",
    ...(proposing?.disputeReason
      ? {
          disputeReason: proposing.disputeReason,
          disputeBy: toRole(proposing.proposedBySide),
        }
      : {}),
    ...(change
      ? {
          proposalReason: `바꾸자는 안 ${signedText(change.terms)} · ${change.terms.reason ?? ""}`,
        }
      : {}),
    ...(b.repairCaseId ? { repairId: b.repairCaseId } : {}),
    ...(b.waiting?.exclude
      ? {
          excludeProposal: {
            by: toRole(b.waiting.proposedBySide),
            reason: b.waiting.terms.reason ?? "",
            at: b.waiting.proposedAt,
          },
        }
      : {}),
    ...(b.status === "EXCLUDED" ? { excluded: true } : {}),
    availableActions: itemActionsOf(b),
    server: b.waiting ? { proposalId: b.waiting.proposalId } : {},
  }
}

const transferFromBody = (t: SettlementTransferBody): Transfer => {
  const direction = t.direction === "REFUND" ? "반환" : "추가 송금"
  const by = toRole(t.recordedBySide)
  return {
    id: t.id,
    by,
    amount: t.amount,
    direction,
    at: t.paidOn,
    confirmed: t.response === "ACK",
    server: {
      versionNo: t.versionNo,
      response: t.response,
      byReceiver: by === receiverOf(direction),
      confirmedAmount: t.confirmedAmount,
      sameAsTransferId: t.sameAsTransferId,
      availableActions: only(TRANSFER_ACTIONS, t.availableActions),
      // 이전 값(from)은 수리 지불과 같이 지금 보이는 송금의 금액·날짜에서 셈해요(fixesOf)
      corrections: fixesOf(
        (t.corrections ?? []).map((c): ServerCorrection => ({
          ...c,
          requestedBy: c.requestedBySide,
          newPartName: null,
          photos: [],
          availableActions: c.availableActions ?? [],
        })),
        { amount: String(t.amount), paidOn: t.paidOn },
        new Map(),
      ),
    },
  }
}

// 서버 정산 → 화면 모델(호실의 정산 머리·보증금·항목·송금)
export const settlementFromDetail = (
  b: SettlementDetailBody,
): SettlementServerState => ({
  id: b.id,
  depositStatus: b.depositStatus,
  depositAgreed: b.deposit?.agreedAmount ?? null,
  depositWaiting: depositOfferOf(b),
  items: (b.items ?? []).map((i) =>
    settlementItemFromBody(b.roomRecordId, i, b.mySide),
  ),
  candidates: (b.candidates ?? []).map((c) => ({
    repairId: c.repairCaseId,
    amount: c.amount,
    from: c.direction === "ADD" ? "임대인" : "임차인",
    owedTo: c.direction === "ADD" ? "임차인" : "임대인",
  })),
  sheet: b.sheet
    ? {
        undecidedRepairIds: b.sheet.undecidedRepairCaseIds,
        calculatedAmount: b.sheet.calculatedAmount,
        referenceAmount: b.sheet.referenceAmount,
        openDeduct: b.sheet.openDeduct,
        openAdd: b.sheet.openAdd,
      }
    : null,
  snapshotNo: b.snapshotNo,
  createdAt: b.createdAt,
  unansweredForMe: b.unansweredForMe,
  finishRequestedBy: b.finishRequestedBy ? toRole(b.finishRequestedBy) : null,
  availableActions: [
    ...only(SETTLEMENT_ACTIONS, b.availableActions),
    ...depositAnswers(b),
  ],
  transfers: (b.transfers ?? []).map(transferFromBody),
  confirmedRefund: b.confirmedRefund ?? 0,
  confirmedExtra: b.confirmedExtra ?? 0,
})

// 받은 본문이 정산 모양인지(다르면 화면 모델로 바꾸지 않고 앞서 받은 정산을 둬요)
export const isSettlementBody = (b: unknown): b is SettlementDetailBody => {
  const v = b as Partial<SettlementDetailBody> | null
  return (
    typeof v?.id === "string" &&
    typeof v.snapshotNo === "number" &&
    typeof v.unansweredForMe === "number" &&
    Array.isArray(v.availableActions) &&
    (v.transfers === undefined || Array.isArray(v.transfers)) &&
    (v.items === undefined || Array.isArray(v.items))
  )
}

// 호실의 정산(아직 열지 않았으면 404 NOT_FOUND)
export const getRoomSettlement = (request: HttpRequest, roomId: string) =>
  request<SettlementDetailBody>("GET", endpoints.openSettlement(roomId))

// 정산 상세
export const getSettlement = (request: HttpRequest, id: string) =>
  request<SettlementDetailBody>("GET", endpoints.settlement(id))
