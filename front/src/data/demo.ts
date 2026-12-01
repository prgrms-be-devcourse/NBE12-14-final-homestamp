import { formatWon } from "@/lib/money"
import { PART_TEMPLATES, type RoomPart } from "@/lib/room-parts"
export type Role = "임차인" | "임대인"
// 하자 인정(GLOSSARY): 확인 기다림 / 맞아요 / 보충 요청됨(보류) / 이견 / 확인 없음
export type Ack = "상대 미확인" | "확인 대기" | "확인됨" | "보충 요청" | "이견"
export type Money = "미정" | "합의 대기" | "합의됨" | "이견" | "비용 없음"
export type RepairStatus = "확인 전" | "확인 완료" | "처리 중" | "처리 완료"
export interface RecordTarget {
  kind: "repair" | "inspection" | "part-photo"
  id: string
}
export interface Event {
  target?: RecordTarget
  id: string
  roomId: string
  text: string
  by: string
  at: string
  privateTo?: Role
  // 대상 이름(수리 건 제목 등). 있으면 text에는 행동부터 들어 있어요(서버 경과, http-timeline). 목업은 text 첫 토막이 대상이에요
  subject?: string
  // 서버 경과의 원래 대상(06 4장 timeline target). 원인 설명·고친 내용 응답처럼 수리 건이 아닌 대상을 그 수리 건 경과에 붙일 때 써요
  ref?: { kind: string; id: string }
}
export interface AmountOffer {
  id: string
  by: Role
  amount: number
  reason: string
  round: number
  status: Money
  at: string
  disputeReason?: string
  disputeBy?: Role
}
export interface Transfer {
  id: string
  by: Role
  amount: number
  direction: "반환" | "추가 송금"
  at: string
  confirmed: boolean
  // HTTP: 서버가 준 송금 값(06 4-8 정산 상세의 transfers). 목업에는 없어요.
  server?: TransferServerState
}
export interface TransferServerState {
  // 이 송금의 판 번호. 응답할 때 본 번호(seenVersionNo)로 보내요
  versionNo: number
  // 기록하지 않은 측의 지금 응답
  response: "PENDING" | "ACK" | "NEED_MORE" | "DISPUTE"
  // 받은 측이 남긴 기록([받았어요(혼자)])인지. 반환은 세입자, 추가 송금은 집주인이 받은 측이에요
  byReceiver: boolean
  // 상대가 확인한 금액(확인 전이면 null)
  confirmedAmount: number | null
  // 같은 송금으로 묶인 보낸 쪽 기록(SET-4e: 금액이 달라 받은 금액을 따로 적음)
  sameAsTransferId: string | null
  // 이 송금에 지금 누를 수 있는 행동(respond)
  availableActions: string[]
}
export interface CauseClaim {
  id: string
  by: Role
  basis: string
  text: string
  at: string
  responses: { by: Role; agree: boolean; reason: string; at: string }[]
  // 근거 종류가 '업체·전문가 소견'이면 업체명, '다른 사람에게 들었어요'면 누구에게서인지(선택)
  company?: string
  source?: string
  photos?: string[]
  // 이전 방식(문장만 바로 고침)으로 남은 기록 표시용. 새로 고치면 언제나 새 설명을 만들고 이전 설명에 supersededBy를 남깁니다(decisions 2026-11-13).
  edits?: { text: string; at: string }[]
  supersededBy?: string
  supersedes?: string
  // 서버가 이 설명에 지금 응답할 수 있다고 했는지(06 4-6 causeNotes[].canRespond). 목업은 비워 둬요
  canRespond?: boolean
}
// 진행 상황(REP-6, 08 5-2). 원래 하자 기록은 그대로 두고 지금 상황을 더해요. 고칠 수 없어요
export interface ProgressNote {
  id: string
  by: Role
  text: string
  // [상황이 바뀌었어요]를 켜서 상대에게 확인을 요청했는지(REP-6d)
  asksCheck: boolean
  at: string
  // 진행 상황 사진(단계 PROGRESS). 화면은 썸네일 주소나 정해진 표시예요
  photos: string[]
  // 상대의 지금 답. [상황이 바뀌었어요]가 아니거나 답 전이면 없어요
  response?: {
    by: Role
    answer: "맞아요" | "보류" | "이견"
    reason: string
    at: string
  }
  // 보는 사람이 지금 답할 수 있는지(서버 canRespond)
  canRespond?: boolean
}
export interface AfterRecord {
  id: string
  title: string
  by: Role
  at: string
  photos: string[]
  description: string
}
// 부담 안 = (누가, 얼마) 줄 목록. 합 = 전체 금액. 제3자는 짧은 설명만 받습니다(상태와 규칙 E).
export interface BurdenLine {
  side: Role | "제3자"
  label?: string
  amount: number
}
export interface Proposal {
  lines?: BurdenLine[]
  at?: string
  withdrawn?: boolean
  // HTTP: 서버가 마지막 안(last)으로 준 닫힌 안. 거둠·금액이 바뀌어 닫힘을 응답으로 가를 수 없어 "닫힘"으로만 보여요
  closed?: boolean
  totalChanged?: boolean
  closedReason?: string
  // 제안 철회 시 되돌릴 직전 상태(없으면 미정)와 그때의 이력 길이
  restore?: Proposal | null
  restoreHistoryLength?: number
  by: Role
  amount: number
  payer: Role | "나눠서"
  status: Money
  round?: number
  previous?: { amount: number; payer: Role | "나눠서" }
  tenantAmount?: number
  reason?: string
  disputeReason?: string
  disputeBy?: Role
}
// 지불 금액 응답의 보류·이견(MONEY-2). kind가 없으면 이전 방식의 금액 이견이에요.
// closed: 기록한 쪽이 보충하고 다시 확인을 요청해 이 응답이 지난 것이 됨(이력으로 남아요)
export interface PaymentDispute {
  by: Role
  reason: string
  at: string
  kind?: "보류" | "이견"
  closed?: boolean
}
// 사실 정정 요청(상태와 규칙 G). 원래 값(from)은 지우지 않고 나란히 남깁니다.
export interface FactCorrection<T = string | number> {
  id: string
  by: Role
  field: string
  from: T
  to: T
  reason: string
  at: string
  // 고치기(상태와 규칙 G): 도장 전이면 바로 반영(mode '확인 전'), 도장 뒤면 확인 대기 → 반영(상대 확인) / 거절 / 철회(화면: 거둠)
  // / 대체됨(같은 칸을 다시 고쳐 닫힘) / 처리 완료로 닫힘(REP-7l). 미응답이어도 반영하지 않습니다.
  // mode의 '상대 미확인'·'상대 없음'은 이전 규칙으로 남은 기록 표시용입니다. decidedBy = 확인·거절한 쪽
  status: "확인 대기" | "반영" | "거절" | "철회" | "대체됨" | "처리 완료로 닫힘"
  mode?: "확인 전" | "상대 확인" | "상대 미확인" | "상대 없음"
  rejectReason?: string
  decidedAt?: string
  // 요청할 때의 기록 모습 번호, 반영될 때 이전 내용에 달려 있던 이견(이력 보존)
  baseVersion?: number
  priorDispute?: string
  // 부위 고치기면 새 부위의 roomPartId(to는 화면 글자 "구역 · 부위")
  toPartId?: string
  photosFrom?: string[]
  photosTo?: string[]
  decidedBy?: Role
  // 점검 정정의 기다림 타이머(시연)
  wait?: "재통지" | "미확인"
  // 상대 응답이 보류(더 필요한 게 있어요)·이견(사실과 달라요)이면 status는 '거절'이고 그 종류(없으면 이전 방식 거절)
  answerKind?: "보류" | "이견"
  // [사진 더해서 다시 요청]: 지난 응답 이력, 더한 근거, 마지막 다시 요청 시각(7일에 한 번)
  answers?: { kind?: "보류" | "이견"; reason: string; by?: Role; at?: string }[]
  supplements?: { text: string; photos: number; at: string }[]
  evidencePhotos?: string[]
  reaskedAt?: string
}
export interface Payment {
  version?: number
  paidOn?: string
  id: string
  by: Role
  payer?: Role | "제3자"
  payee?: Role | "업체" | "제3자"
  amount: number
  confirmed: boolean
  payerLabel?: string
  payeeLabel?: string
  evidence?: string
  photos?: string[]
  at?: string
  disputes?: PaymentDispute[]
  // 금액(숫자)·낸 날짜(글자) 고친 내용. HTTP는 서버 값을 글자로 받아요
  corrections?: FactCorrection<string | number>[]
  // 마지막 [보충하고 다시 확인 요청] 시각(ISO). 한 기록에 7일에 한 번이에요.
  reaskedAt?: string
  // 보충하고 다시 요청할 때 더한 설명들(같은 설명을 다시 내는 반복 요청을 막는 데 써요)
  supplements?: { text: string; photos: number; at: string }[]
  // HTTP: 서버가 준 이 지불의 행동(06 4-6 money.payments[].availableActions). 목업에는 없어요
  availableActions?: string[]
}
// HTTP 수리비 칸(06 4-6 money)에서 화면이 버튼과 요청에 쓰는 값(http-repair-view가 채워요)
export interface RepairMoneyServerState {
  // 수리 건의 돈 행동: 지불 기록(payments)·부담 제안(proposals, 내 안이면 [바꾸기])
  actions: ("payments" | "proposals")[]
  // 답을 기다리는 안의 서버 ID(동의·이견·거두기 주소, 제안의 seenProposalId). 없으면 기다리는 안이 없어요
  proposalId?: string
  // 기다리는 안에 할 수 있는 행동: 상대 안이면 agree·dispute, 내 안이면 withdraw
  proposalActions: ("agree" | "dispute" | "withdraw")[]
  // 같이 확인된 지불 합(부담 제안 줄 합이 이 값이어야 해요. 0이면 비용 없음만)
  confirmedTotal: number
}
// inspectionRefs는 과거 시연 연결 메타데이터의 이력 호환성용입니다. 현 MVP에서는 읽거나 새로 기록하지 않습니다.
export type WaitStage = "재통지" | "미확인"
// 수리 건에 열린 응답 요청 하나(06 4-6 목록 waiting). by가 보는 사람이면 '내 차례', 아니면 '○○ 확인 기다림'
export interface RepairWait {
  // 요청 종류의 화면 이름(하자 확인·종료 확인 등, '내 차례 · ○○'와 같은 글자)
  kind: string
  // 답할 측
  by: Role
  // 기한이 지나 확인 없음(UNCONFIRMED). 정산 완료 전까지 늦게 답할 수 있어요
  unconfirmed: boolean
  // 기다림이고 기한이 정해졌을 때만(ISO). 없으면 남은 시간을 보이지 않아요(NOTI-4b)
  dueAt?: string
  // 확인 없음의 이유 문구
  reason?: string
}
export type SoloReason =
  "상대 미확인" | "상대 수신 거부" | "상대 탈퇴" | "상대 없음"
// 표현 정정(화면: '글 수정'): 제목·설명을 바로 고치고 수정 전·후를 이력으로 남깁니다. photosAdded는 이전 방식(사진 보충) 기록 호환용
export interface TextEdit {
  by: Role
  at: string
  titleBefore?: string
  titleAfter?: string
  before: string
  after: string
  photosAdded?: number
}
export interface Repair {
  // 합의 뒤 '바꾸자는 새 제안'(E): 상대가 동의할 때까지 지금 합의(proposal)가 그대로 쓰여요
  changeProposal?: Proposal
  // 이전 방식(바로 반영)의 글 수정 이력. 새 고치기는 corrections에 남습니다
  edits?: TextEdit[]
  // 잘못 올린 사진 표시(PHO-9): 수리 전 사진 순번. 지우지 않고 흐리게 맨 뒤로
  wrongPhotos?: number[]
  // 기다림 타이머(시연): 응답이 필요한 요청별 단계. 키: ack, close, proposal, pay:<지불 id>, fix:<정정 id>
  waits?: Record<string, WaitStage>
  // 하자 응답의 보류(더 필요한 게 있어요)·이견(사실과 달라요)과 사유(08 2장)
  ackDispute?: {
    by: Role
    type: "보류" | "이견"
    reason: string
    at: string
  }
  // 마지막 [보충하고 다시 확인 요청] 시각(ISO). 한 기록에 7일에 한 번이에요.
  reaskedAt?: string
  // 보충하고 다시 요청할 때 더한 설명들(같은 설명을 다시 내는 반복 요청을 막는 데 써요)
  supplements?: { text: string; photos: number; at: string }[]
  // 앞모습 번호(고친 내용이 반영될 때마다 +1). 확인할 때 본 번호와 비교해요.
  version?: number
  startFlag?:
    | "상대 확인 전 수리 시작"
    | "보충 요청 중 수리 시작"
    | "이견 유지 중 수리 시작"
  soloReason?: SoloReason
  recurrenceOf?: string
  corrections?: FactCorrection<string>[]
  // 사진별 '링크에서 숨김'. 키: b:<수리 전 순번>, a:<수리 후 기록 id>:<순번>, l:<이전 형식 수리 후 순번>
  hiddenPhotos?: string[]
  // HTTP: 서버가 준 수리 전 사진(06 4-5 PhotoCard)을 화면 키(b:<순번>)로 찾게 둔 값. 지운 사진은 없어요. 목업에는 없어요.
  // 숨김·잘못 올림 표시는 위 hiddenPhotos·wrongPhotos에 서버 값으로 채워요
  serverPhotos?: Record<string, PhotoServerState>
  // HTTP: 서버가 준 수리비 칸(06 4-6 money, #545)의 버튼과 기다리는 안 ID. 있으면 수리비·지불 버튼은 이 값으로만 그려요. 목업에는 없어요
  moneyServer?: RepairMoneyServerState
  privacyMasks?: PhotoMask[]
  // 통지 상태(시나리오 5 · 목업): 발송 요청됨 → 발송 성공 → 링크 열람. 상대 연결 시 단독 종료 건의 종료 확인 요청 여부
  notifyLog?: { label: string; at: string }[]
  linkViews?: number
  confirmRequested?: boolean
  inspectionRefs?: string[]
  // 서버가 준 마지막 당사자 행동 시각(ISO, 06 4-6 lastActionAt). "N일째"·오래 멈춘 건을 이 값으로 세요. 목업은 경과 기록으로 셉니다
  lastActionAt?: string
  // 서버가 준 등록 시각(ISO). 여러 번 받은 수리 건을 서버와 같은 순서(새것부터)로 두는 데 써요. 목업은 없음
  createdAt?: string
  // 서버가 준 열린 응답 요청(06 4-6 목록 waiting). 있으면 '내 차례'의 하자·종료·비용 제안 확인을 이 값으로 정해요.
  // 목업과 목록을 받기 전 상세는 없음(상태로 셉니다)
  waiting?: RepairWait[]
  // 서버가 준 종료 확인 요청이 확인 없음이 됐을 때(06 4-6 상세 closeRequest UNCONFIRMED). 목업은 없음
  closeUnconfirmed?: { since?: string; reason?: string }
  id: string
  roomId: string
  title: string
  zone: string
  // 호실 부위 ID(06 4-3 roomPartId). zone은 그 부위의 화면 글자("구역 · 부위")예요. 이전 기록은 없을 수 있어요
  roomPartId?: string
  description: string
  status: RepairStatus
  ack: Ack
  author: Role
  photos: string[]
  art: string
  date: string
  proposal?: Proposal
  // 서버가 준 수리비 상태(목록·상세 money.status). 제안(proposal)이 없을 때 이 값으로 보여요
  moneyStatus?: Money
  proposalHistory?: Proposal[]
  causes?: CauseClaim[]
  progressNotes?: ProgressNote[]
  // 마지막으로 진행 상황을 물은 시각(목업만, 7일에 한 번)
  progressAskedAt?: string
  afterRecords?: AfterRecord[]
  closeBy?: Role
  soloClosed?: Role
  // 혼자 끝낸 처리 완료에 상대가 남긴 이견(마지막 [아직 안 됐어요], 06 REP-5f). 양측 확인이 되면 없어요
  closeObjection?: { by: Role; reason: string; at: string }
  afterPhotos?: string[]
  hidden?: boolean
  notes?: { text: string; by: Role; kind: string; at?: string }[]
  payments?: Payment[]
}
export interface PhotoServerState {
  // 사진 행동 주소(POST /api/photos/{id}/…)에 쓰는 서버 사진 ID
  id: string
  // 내가 올린 사진인지(서버 uploadedBy가 내 측). '내 사진 관리'에는 내 사진만 보여요
  mine: boolean
  // 지금 누를 수 있는 사진 행동(hide-on-link·show-on-link·mark-wrong·unmark-wrong)
  availableActions: string[]
}
// 점검 하자 항목의 이견 기록(누가·사유·시각). 원본 기록은 그대로 두고 덧붙입니다.
// kind: 점검 항목 응답의 보류(더 필요한 게 있어요)·이견(사실과 달라요). 없으면 이전 방식의 이견이에요.
// closed: 기록한 쪽이 보충하고 다시 확인을 요청해 이 응답이 지난 것이 됨(이력으로 남아요)
export interface InspectionDispute {
  by: Role
  reason: string
  at: string
  kind?: "보류" | "이견"
  closed?: boolean
}
// 개인정보 이유로 가린 사진(팀 회의 결정): 삭제 기능은 두지 않고, 올린 사람이 가리면 흐리게 보이며 "개인정보 이유로 가림"이 남아요.
// 되돌릴 수 없고, 상대는 가린 데에 이견을 덧붙일 수 있어요. key: 수리 전 b:<순번>, 수리 후 a:<기록 id>:<순번>, 점검 항목 <순번>
export interface PhotoMask {
  key: string
  by: Role
  at: string
  objections?: InspectionDispute[]
}
export interface Inspection {
  version?: number
  id: string
  roomId: string
  kind: "in" | "out"
  title: string
  zone: string
  // 호실 부위 ID(06 4-3 roomPartId). zone은 그 부위의 화면 글자("구역 · 부위")예요. 이전 기록은 없을 수 있어요
  roomPartId?: string
  description: string
  photos: string[]
  ack: Ack
  author: Role
  art: string
  late?: boolean
  afterEnd?: boolean
  solo?: boolean
  publication?: "draft" | "requested"
  disputes?: InspectionDispute[]
  // 정정(상태와 규칙 G·H): 표현 정정 이력, 사실 정정(부위·항목 삭제), 빠진 하자 추가 요청. 원래 기록은 지우지 않습니다.
  edits?: TextEdit[]
  // 덧붙이기(사진 추가)와 잘못 올린 사진 표시(PHO-9)
  photoAdds?: { by: Role; at: string; count: number; afterConfirm: boolean }[]
  wrongPhotos?: number[]
  privacyMasks?: PhotoMask[]
  corrections?: FactCorrection<string>[]
  removed?: boolean
  addRequest?: FactCorrection<string>
  // 점검 확인 요청의 기다림 타이머(시연)
  wait?: "재통지" | "미확인"
  // 마지막 [보충하고 다시 확인 요청] 시각(ISO, 한 항목에 7일에 한 번)과 보충 이력
  reaskedAt?: string
  supplements?: { text: string; photos: number; at: string }[]
  // HTTP: 서버가 준 항목 값(06 4-7 GET /api/inspections/{id}의 items). 목업에는 없어요.
  server?: InspectionItemServerState
}
export interface InspectionItemServerState {
  // 이 항목에 지금 누를 수 있는 행동(respond·supplement)
  availableActions: string[]
  // "잠긴 뒤 추가"(INSP-1e)
  addedAfterLock: boolean
}
// ERD photo.inspection_id + room_part_id + MOVE_IN/MOVE_OUT에 대응하는 목업.
// 하자 항목과 달리 확인 상태를 갖지 않습니다. zone은 기존 화면의 부위 키입니다.
export interface PartPhoto {
  sharedOnLink?: boolean
  id: string
  roomId: string
  kind: "in" | "out"
  zone: string
  // 호실 부위 ID(06 4-3 roomPartId). zone은 그 부위의 화면 글자("구역 · 부위")예요. 이전 기록은 없을 수 있어요
  roomPartId?: string
  title: string
  description: string
  photos: string[]
  author: Role
  recordedAt: string
  late?: boolean
  afterEnd?: boolean
}
export interface Settlement {
  id: string
  roomId: string
  title: string
  amount: number
  direction: "가산" | "차감"
  status: Money
  by: Role
  reason: string
  proposalReason?: string
  disputeReason?: string
  disputeBy?: Role
  round?: number
  history?: Omit<Settlement, "history">[]
  // 수리 건에서 온 후보로 넣은 항목(출처: 수리 건), 원상복구 부위 연결
  repairId?: string
  zone?: string
  // 빼기 제안(ERD proposal.exclude): 상대가 동의해야 정산에서 빠집니다
  // 제안 철회(1-2): 처음 제안을 철회하면 항목 자체가 직전 상태(없음)로 돌아가요. 이력은 보존
  withdrawn?: boolean
  // (자동) 수리 건 변경: 서버가 다시 확인 대기로 돌림. 실제로 수리 건을 바꾼 측(changedBy)은 제안자와 따로 남깁니다
  // pending: 수리 건 돈 상태가 미정·합의 대기·이견이라 금액을 아직 정할 수 없음(0원으로 바꾸지 않고 이전 금액을 따로 보여 줌)
  autoChange?: {
    from: number
    fromStatus?: Money
    to?: number
    at: string
    changedBy: Role
    pending?: boolean
    moneyStatus?: string
  }
  excludeProposal?: { by: Role; reason: string; at: string }
  excluded?: boolean
  excludeHistory?: { by: Role; reason: string; at: string; result: string }[]
  // HTTP: 서버가 준 이 항목의 행동(06 4-8 items[].availableActions + 기다리는 안의 행동, http-settlement-view가 화면 이름으로 바꿔요)
  availableActions?: string[]
  // HTTP: 답을 기다리는 안의 서버 ID(동의·이견·거두기 주소와 바꾸기·빼기의 seenProposalId). 없으면 기다리는 안이 없어요. 목업에는 없어요
  server?: { proposalId?: string }
}
export interface Room {
  id: string
  name: string
  members?: Partial<Record<Role, string>>
  address: string
  since: string
  status: "거주 중" | "거주 종료" | "정산 완료"
  connection: "연결 전" | "초대됨" | "연결됨" | "거절됨"
  deposit?: number
  createdAt?: string
  inviteLinks?: InviteLink[]
  transferBy?: Role
  received: boolean
  transferAmount?: number
  endRequested?: boolean
  // 정산 끝내기(06 SET-5): 요청한 쪽, 요청 시각(ISO), 요청할 때의 정산 모습(바뀌면 요청이 닫혀요)
  finishBy?: Role
  finishAt?: string
  finishSnapshot?: string
  // 닫힌 끝내기 요청: 정산이 바뀌어 닫힘(5b) / 상대가 아직 안 끝났어요(5c, 다시 요청은 7일 뒤)
  finishClosed?: {
    reason: "changed" | "not-yet"
    by?: Role
    text?: string
    at: string
  }
  // 혼자 끝낸 정산(5d): "정산 완료(○○ 확인)"
  finishedAlone?: Role
  creator?: Role
  phone?: string
  invitedAt?: string
  depositBy?: Role
  depositConfirmed?: boolean
  depositOffer?: AmountOffer
  depositHistory?: AmountOffer[]
  transfers?: Transfer[]
  // 시연용 상대 상태: 비회원 상대의 수신 거부, 연결된 상대의 탈퇴
  optedOut?: boolean
  counterpartLeft?: boolean
  // 입주 점검(호실당 하나, 상태와 규칙 H). 먼저 작성한 쪽이 기준 기록 작성자. 확인 요청은 점검 전체 단위.
  moveIn?: InspectionSession
  // 퇴거 점검도 입주 점검과 같은 규칙(호실당 하나, 먼저 작성한 쪽이 기준, 전체 확인 요청)
  moveOut?: InspectionSession
  // 같은 집 기록이 두 개일 때 상대 기록에 합류하면 내 기록은 '합류 전 기록'(읽기만)
  preJoinOf?: string
  // 집주인 쪽 거주 종료 요청의 기다림 타이머(시연)와 미확인 뒤 적용 여부
  endWait?: "재통지" | "미확인"
  endUnconfirmed?: boolean
  // 정산 초대 링크(거주 종료 뒤 연결되지 않은 상대에게, 내용 없음)
  settlementLinks?: {
    id: string
    issuedAt: string
    invalidatedAt?: string
    invalidatedReason?: string
  }[]
  shareTarget?: { kind: "repair" | "inspection"; id: string }
  // HTTP: 서버가 준 원래 값(06 4-3 GET /api/rooms, /api/rooms/{id}). 위 화면 칸은 이 값에서 바꿔 채우고,
  // 바꾸며 뭉뚱그린 상태(공유 그만둠·탈퇴·합류 전)는 여기서 그대로 읽어요. 목업에는 없어요.
  server?: RoomServerState
  // HTTP: 받은 초대로 만든 호실 자리표(id = partyId). 아직 내 호실이 아니라 기록은 없어요. 목업에는 없어요
  invitation?: InvitationServerState
  // HTTP: 서버가 준 정산 머리(06 4-8 GET /api/rooms/{id}/settlement). null이면 아직 열지 않은 정산(404),
  // 없으면 아직 받지 못했어요(받는 중이거나 받기가 실패함). 목업에는 없어요.
  settlement?: SettlementServerState | null
}
// 정산 머리·보증금·항목·송금(06 4-8 GET /api/settlements/{id})
export interface SettlementServerState {
  // 서버의 정산 ID(요청 주소에 써요)
  id: string
  // 보증금 확인 상태(05 settlement.deposit_status). 화면 말은 "보증금 확인 전"/"둘 다 확인"(08 10장)
  depositStatus: "NOT_ENTERED" | "PENDING" | "AGREED" | "DISPUTE"
  // 둘 다 확인한 보증금(없으면 null)과 답을 기다리는 금액(없으면 null, SET-1)
  depositAgreed: number | null
  depositWaiting: AmountOffer | null
  // 정산 항목(SET-2). 넣은 순서예요. 화면은 이 목록을 정산 항목으로 써요(http-records가 state.settlements로 옮겨요)
  items: Settlement[]
  // 아직 넣지 않은 수리 건 후보(SET-2a). 서버가 순 지출로 센 두 당사자 사이 금액이에요(0원·이미 넣은 수리 건은 없음)
  candidates: { repairId: string; amount: number; from: Role; owedTo: Role }[]
  // 세 칸 계산(SET-3a). 세 칸 자체는 항목 상태로 나눠요. 옛 응답이면 null
  sheet: {
    // 확인 기다림 칸에 함께 보일, 돈이 정해지지 않았고 지불 기록이 있는 수리 건
    undecidedRepairIds: string[]
    // 합의된 항목으로 계산한 금액(보증금 확인 전이면 null)과 확인 전 참고값
    calculatedAmount: number | null
    referenceAmount: number | null
    // 합의되지 않은 공제·추가의 합(계산에는 넣지 않아요)
    openDeduct: number
    openAdd: number
  } | null
  // 정산 모습 번호. 끝내기 확인 때 본 번호(seenVersionNo)로 보내요(SET-5e)
  snapshotNo: number
  createdAt: string
  // 내가 아직 답하지 않은 확인 요청 수(SET-5g)
  unansweredForMe: number
  // 지금 열린(기다림·미확인) 정산 끝내기 요청을 보낸 측. 없으면 null(SET-5a)
  finishRequestedBy: Role | null
  // 정산에 지금 누를 수 있는 행동(transfers·finish·finish-confirm·finish-not-yet·finish-alone)
  availableActions: string[]
  // 송금 기록(SET-4). 송금 합계는 서버가 센 값(상대가 확인한 것만, 같은 송금으로 묶인 건 한 번)
  transfers: Transfer[]
  confirmedRefund: number
  confirmedExtra: number
}
// 당사자 자리 상태(05 party.status). 서버 값 그대로예요.
export type PartyStatus =
  | "EMPTY"
  | "NUMBER_ONLY"
  | "INVITED"
  | "CONNECTED"
  | "SHARING_STOPPED"
  | "REJECTED"
  | "WITHDRAWN"
export interface RoomServerState {
  mySide: "TENANT" | "LANDLORD"
  counterpartStatus: PartyStatus
  joinedAway: boolean
  // 목록만 줘요(SETTLE·READ_ONLY·NONE). 문구는 화면이 골라요(06 4-3)
  nextStep?: "SETTLE" | "READ_ONLY" | "NONE"
  // 아래는 상세(GET /api/rooms/{id})를 받은 뒤에만 있어요
  myStatus?: PartyStatus
  createdBySide?: "TENANT" | "LANDLORD"
  // 두 측 중 이른 공유 그만둔 시각(ISO). 이 시각 뒤 상대 기록은 보이지 않아요(03 3-1)
  asOf?: string | null
  availableActions?: string[]
  // 상대 자리에 저장된 번호의 가린 모양(06 4-3 counterpartMaskedPhone). 원래 번호는 서버가 주지 않아요
  counterpartMaskedPhone?: string | null
  // 거주 종료(06 4-3, ROOM-9, #445). 공유를 그만둔 뒤에도 양쪽에 그대로 보여요(03 B "예외 둘")
  endRequest?: RoomEndRequest | null
  endedAt?: string | null
  endSoloReason?: string | null
}
// 받은 초대 한 줄의 서버 값(06 4-3 GET /api/invitations). 연결 전이라 호실 기록 ID·별칭·번호는 없어요
export interface InvitationServerState {
  // 초대받은 자리. 연결·거절 주소에 써요(/api/invitations/{partyId}/connect)
  partyId: string
  // 초대 회차. 연결·거절 본문에 보내요(#437)
  inviteId: string
  // 초대한 사람의 가린 이름(03 6-1). 탈퇴했으면 null
  inviterName: string | null
}
// 집주인 측이 연 가장 최근 거주 종료 요청(06 4-3 endRequest). 닫힌 것도 와요
export interface RoomEndRequest {
  status: "WAITING" | "UNCONFIRMED" | "ANSWERED" | "WITHDRAWN" | "CLOSED"
  openedAt: string
  // 미확인이 되는 기한. 거주 종료 요청 문자가 아직 없어 지금은 비어 있어요(NOTI-4b: 비면 남은 시간을 보이지 않음)
  dueAt: string | null
  // 세입자의 "아직 살고 있어요" 사유
  rejectReason: string | null
}
// 초대 링크 목업(ERD link). 번호 값은 남기지 않고 발급·무효 사실만 남깁니다.
export interface InviteLink {
  id: string
  issuedAt: string
  views?: number
  invalidatedAt?: string
  invalidatedReason?: "번호 변경" | "연결됨"
}
export interface InspectionServerState {
  // 서버의 점검 ID(요청 주소에 써요)
  id: string
  // 점검에 지금 누를 수 있는 행동(items·request-confirm·confirm-all)
  availableActions: string[]
  lockedAt: string | null
  lockReason: "ALL_RESOLVED" | "NO_ITEMS" | "SOLO" | null
  // 상대도 "지금까지 쓴 것으로" 확인 요청을 보낼 수 있게 되는 시각(INSP-1f)
  counterpartCanRequestAt: string
  // 공유를 그만둬 보이는 범위를 고정한 시각. 고정되지 않았으면 null
  asOf: string | null
  // 퇴거 점검의 나란히 보기(06 4-7 sideBySide, INSP-3b): 기록이 있는 부위마다 그 부위의 기록 ID와 표시. 입주 점검에는 없어요
  sideBySide?: SideBySidePart[]
}
export interface SideBySidePart {
  roomPartId: string
  partName: string
  // 입주 항목이 있으면 PREEXISTING("입주 기존 하자"), 없고 수리 건이 있으면 DURING_STAY("거주 중 하자"), 퇴거 항목만 있으면 null
  mark: "PREEXISTING" | "DURING_STAY" | null
  moveInItemIds: string[]
  repairCaseIds: string[]
  moveOutItemIds: string[]
}
export interface InspectionSession {
  author: Role
  status: "작성 중" | "확인 요청" | "잠김"
  startedAt: string
  requestedAt?: string
  noDefects?: boolean
  noDefectsConfirmedBy?: Role
  // 상대 없음으로 혼자 마친 점검(단독 기록). 상대가 연결되면 확인 요청이 한 번에 갑니다.
  soloLocked?: boolean
  // 늦은 입주 점검(INSP-2a): 입주일보다 늦게 시작했으면 시작한 날(YYYY-MM-DD). 화면에 "입주 후 등록(날짜)"
  lateOn?: string
  // HTTP: 서버가 준 점검 값(06 4-7 GET /api/inspections/{id}). 있으면 상태·잠김은 서버 값 그대로 써요(화면이 잠금을 계산하지 않음, #326). 목업에는 없어요.
  server?: InspectionServerState
}
export interface Notice {
  id: string
  // 계정 알림(번호 인증 해제 등)은 빈 문자열
  roomId: string
  title: string
  // 받는 측. 목업만 채워요(서버는 이미 내 알림만 줘요)
  to?: Role
  read: boolean
  repairId?: string
  // 서버 알림(HTTP)만 채워요: 응답 필요·알려 줌·서비스 안내, 주제, 만든 시각, 누르면 갈 기록
  kind?: "RESPONSE" | "INFO" | "SERVICE"
  topic?: string
  createdAt?: string
  target?: { kind: string; id: string }
}
export interface DemoState {
  rooms: Room[]
  repairs: Repair[]
  inspections: Inspection[]
  partPhotos: PartPhoto[]
  settlements: Settlement[]
  events: Event[]
  notices: Notice[]
  // 호실별 수리 건 목록의 기준 시각(06 4-6 목록 asOf, 호실 ID → ISO 또는 null). HTTP만 채워요(목업은 없음)
  repairListAsOf?: Record<string, string | null>
  // 호실별 부위 목록(호실 ID → 부위). 목업만 채워요. 호실을 만들 때 기본 목록을 복사해요(lib/room-parts)
  roomParts?: Record<string, RoomPart[]>
  // 호실마다 경과 기준 시각(06 4장 timeline asOf). 공유를 그만둔 뒤면 그 시각, 아니면 null. 목업은 비워 둬요
  timelineAsOf?: Record<string, string | null>
  // 받은 초대(06 4-3 GET /api/invitations)로 만든 호실 자리표. HTTP만 채워요(목업은 rooms의 초대 번호로 걸러요)
  invitations?: Room[]
}
export const uid = () => crypto.randomUUID()
export const won = formatWon
export const other = (role: Role): Role =>
  role === "임차인" ? "임대인" : "임차인"
// API 연결 시 이 초기 데이터와 useDemo의 명령 함수를 서버 저장소로 교체합니다.
// 실제 서비스 시작 상태: 아무 기록도 없어요. 가입한 회원이 호실을 만들거나 초대를 받아 연결하면서 채워져요.
export const emptyState = (): DemoState => ({
  rooms: [],
  repairs: [],
  inspections: [],
  partPhotos: [],
  settlements: [],
  events: [],
  notices: [],
})
export function createDemo(): DemoState {
  return {
    rooms: [
      {
        id: "302",
        name: "연남하우스 302호",
        address: "서울시 마포구 연남동 · A동",
        since: "2026-03-01",
        status: "거주 중",
        connection: "연결됨",
        deposit: 10000000,
        received: false,
        moveIn: {
          author: "임차인",
          status: "확인 요청",
          startedAt: "2026. 3. 1.",
          requestedAt: "2026. 3. 1.",
        },
      },
      {
        id: "201",
        name: "망원빌라 201호",
        address: "서울시 마포구 망원동 · B동",
        since: "2024-05-01",
        status: "거주 종료",
        connection: "연결됨",
        deposit: 10000000,
        depositConfirmed: true,
        received: false,
        moveIn: {
          author: "임차인",
          status: "확인 요청",
          startedAt: "2024. 5. 1.",
          requestedAt: "2024. 5. 1.",
        },
        moveOut: {
          author: "임차인",
          status: "확인 요청",
          startedAt: "2026. 10. 30.",
          requestedAt: "2026. 10. 30.",
        },
      },
    ],
    repairs: [
      {
        id: "leak",
        roomId: "302",
        title: "욕실 천장 누수",
        zone: "욕실 · 천장",
        description:
          "비가 온 뒤 천장에 물 자국이 생겼어요. 물방울이 떨어지는 부분과 주변 상태를 함께 기록했습니다.",
        status: "처리 중",
        ack: "확인됨",
        author: "임차인",
        photos: [],
        art: "ceiling",
        date: "2026.11.04",
        proposal: {
          by: "임대인",
          amount: 65000,
          payer: "임대인",
          status: "합의 대기",
        },
      },
      {
        id: "window",
        roomId: "302",
        title: "창틀 실리콘 틈",
        zone: "침실 · 창문",
        description:
          "창틀 틈새로 바람이 들어와 실리콘 보수를 진행했습니다. 수리는 종료했으며 비용 부담은 아직 정하지 않았습니다.",
        status: "처리 완료",
        ack: "확인됨",
        author: "임차인",
        photos: [],
        art: "window",
        date: "2026.10.22",
      },
      {
        id: "wall",
        roomId: "302",
        title: "벽지 모서리 들뜸",
        zone: "거실 · 벽",
        description:
          "책상 옆 벽지 모서리가 일부 들떠 있습니다. 현재 상태를 기록하고 확인을 요청합니다.",
        status: "확인 전",
        ack: "상대 미확인",
        waits: { ack: "미확인" },
        author: "임차인",
        photos: [],
        art: "wall",
        date: "2026.11.06",
      },
      {
        id: "old",
        roomId: "201",
        title: "욕실 천장 누수",
        zone: "욕실 · 천장",
        description: "퇴거 전 수리를 마쳤습니다.",
        status: "처리 완료",
        ack: "확인됨",
        author: "임차인",
        photos: [],
        art: "ceiling",
        date: "2026.08.12",
        proposal: {
          by: "임대인",
          amount: 65000,
          payer: "임대인",
          status: "합의됨",
        },
      },
    ],
    inspections: [
      {
        id: "i1",
        roomId: "302",
        kind: "in",
        title: "입주 당시 벽지 얼룩",
        zone: "거실 · 벽",
        description: "창가 옆 벽지에 작은 얼룩이 있어요.",
        photos: [],
        ack: "확인됨",
        author: "임차인",
        art: "wall",
      },
      {
        id: "i2",
        roomId: "302",
        kind: "in",
        title: "현관 바닥 스크래치",
        zone: "현관 · 바닥",
        description: "입주일에 촬영한 현관 바닥 상태입니다.",
        photos: [],
        ack: "확인 대기",
        author: "임차인",
        art: "floor",
      },
      {
        id: "i3",
        roomId: "201",
        kind: "in",
        title: "입주 당시 벽지 얼룩",
        zone: "거실 · 벽",
        description: "입주 첫날 촬영한 기존 얼룩입니다.",
        photos: [],
        ack: "확인됨",
        author: "임차인",
        art: "wall",
      },
      {
        id: "i4",
        roomId: "201",
        kind: "out",
        title: "퇴거 당시 벽지 상태",
        zone: "거실 · 벽",
        description: "입주 때와 같은 부위를 비교해 주세요.",
        photos: [],
        ack: "확인 대기",
        author: "임차인",
        art: "wall",
      },
    ],
    partPhotos: [],
    settlements: [
      {
        id: "s1",
        roomId: "201",
        title: "욕실 누수 수리비 환급",
        amount: 65000,
        direction: "가산",
        status: "합의됨",
        by: "임대인",
        reason: "임대인 부담, 임차인이 업체에 먼저 지불",
      },
      {
        id: "s2",
        roomId: "201",
        title: "관리비 미납",
        amount: 70000,
        direction: "차감",
        status: "합의됨",
        by: "임대인",
        reason: "퇴거 월 관리비 정산",
      },
      {
        id: "s3",
        roomId: "201",
        title: "벽지 도배",
        amount: 150000,
        direction: "차감",
        status: "이견",
        by: "임대인",
        reason: "임차인 의견: 입주 당시에도 존재한 얼룩",
      },
    ],
    events: [
      {
        id: "e1",
        target: { kind: "repair", id: "leak" },
        roomId: "302",
        text: "욕실 천장 누수 · 비용 부담 65,000원 제안",
        by: "임대인",
        at: "2026.11.06 15:00",
      },
      {
        id: "e2",
        target: { kind: "repair", id: "wall" },
        roomId: "302",
        text: "벽지 모서리 들뜸 · 하자 등록",
        by: "임차인",
        at: "2026.11.06 11:00",
      },
      {
        id: "e3",
        target: { kind: "repair", id: "leak" },
        roomId: "302",
        text: "욕실 천장 누수 · 수리 시작",
        by: "임대인",
        at: "2026.11.05 10:00",
      },
      {
        id: "e4",
        target: { kind: "repair", id: "leak" },
        roomId: "302",
        text: "욕실 천장 누수 · 사실 기록 확인",
        by: "임대인",
        at: "2026.11.04 14:20",
      },
      {
        id: "e5",
        roomId: "201",
        text: "벽지 도배 · 정산 항목에 이견 등록",
        by: "임차인",
        at: "2026.11.04 09:20",
      },
    ],
    notices: [
      {
        id: "n1",
        roomId: "302",
        title: "욕실 천장 누수의 비용 부담 제안을 확인해 주세요.",
        to: "임차인",
        read: false,
        repairId: "leak",
      },
      {
        id: "n2",
        roomId: "302",
        title: "벽지 모서리 들뜸의 사실 기록 확인 요청이 도착했어요.",
        to: "임대인",
        read: false,
        repairId: "wall",
      },
    ],
  }
}

// 구역별 기본 부위 이름(V7 기본 목록). 호실마다 실제 부위는 부위 목록 API(roomPartId)로 받아요
export const partGroups: Record<string, string[]> = PART_TEMPLATES.reduce<
  Record<string, string[]>
>((g, t) => ({ ...g, [t.zone]: [...(g[t.zone] || []), t.name] }), {})
