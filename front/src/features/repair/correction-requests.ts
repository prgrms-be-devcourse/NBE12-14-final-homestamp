import { endpoints } from "@/api/endpoints"
import { post, postWithPhotos, type RecordRequest } from "@/api/records"
import type { FactCorrection, Role } from "@/data/demo"
import { pendingValue } from "@/lib/corrections"
import { AMOUNT_FIELD, PAID_ON_FIELD } from "@/lib/repair-rules"

// 고친 내용의 요청 본문(06 4-6 고치기 줄, REP-7, #345). 화면(repair-records·repair-payments)은 이 함수로만 요청을 만들어요.
// 목업은 요청 모양과 상관없이 화면 규칙(lib/repair-rules)으로 처리하고, HTTP는 이 본문을 그대로 보내요.
type C = FactCorrection<string | number>

const REPAIR_CASE = "REPAIR_CASE"
const PAYMENT = "PAYMENT"
type SettlementTransferKind = "SETTLEMENT_TRANSFER"

// 응답: 맞아요·보류·이견 모두 본 앞모습 번호를 보내요(REP-7d·7j). 사유는 보류·이견일 때만
export function respondRequest(
  correctionId: string,
  answer: "ACK" | "NEED_MORE" | "DISPUTE",
  seenVersionNo: number,
  reason?: string,
): RecordRequest {
  return post(
    endpoints.correctionAction(correctionId, "respond"),
    answer === "ACK"
      ? { answer, seenVersionNo }
      : { answer, reason, seenVersionNo },
  )
}

// 보충과 [사진 더해서 다시 요청]의 본문 {description, uploadTickets}(06 4-6). 근거 사진은 보내기 전에 호실 업로드 표로 올려요(api/photo-uploads)
export function evidenceRequest(
  path: string,
  data: { text: string; photos: readonly string[] },
): RecordRequest {
  const body = { description: data.text.trim() || null }
  return data.photos.length
    ? postWithPhotos(path, body, data.photos)
    : post(path, { ...body, uploadTickets: [] })
}
export const resubmitRequest = (
  correctionId: string,
  data: { text: string; photos: readonly string[] },
) => evidenceRequest(endpoints.correctionAction(correctionId, "resubmit"), data)

// [모두 확인]: 화면에 보인, 내가 답할 확인 전 고친 내용 목록과 앞모습 번호(다르면 VERSION_CONFLICT).
// 지불이면 targetKind PAYMENT와 지불 ID·지불 판 번호예요
export function acceptAllRequest(
  targetId: string,
  list: readonly C[],
  role: Role,
  seenVersionNo: number,
  targetKind: typeof REPAIR_CASE | typeof PAYMENT = REPAIR_CASE,
): RecordRequest {
  return post(endpoints.acceptAllCorrections, {
    targetKind,
    targetId,
    seenVersionNo,
    correctionIds: list
      .filter((c) => c.status === "확인 대기" && c.by !== role)
      .map((c) => c.id),
  })
}

// [고치기] {targetKind, targetId, changes, reason}: 창에 채워 둔 값(확인 전 고친 내용이 있으면 그 값)에서 바꾼 칸만 보내요.
export const selectedRepairPartId = (
  repair: { roomPartId?: string },
  list: readonly C[],
) =>
  list.findLast((c) => c.status === "확인 대기" && c.field === "부위")
    ?.toPartId ?? repair.roomPartId

export function editRequest(
  repair: {
    id: string
    title: string
    description: string
    roomPartId?: string
  },
  list: readonly C[],
  next: { title: string; description: string; roomPartId?: string },
  reason: string,
): RecordRequest {
  const changes = [
    { field: "title", label: "제목", now: repair.title, value: next.title },
    {
      field: "description",
      label: "설명",
      now: repair.description,
      value: next.description,
    },
  ]
    .filter(
      (x) => x.value !== String(pendingValue([...list], x.label) ?? x.now),
    )
    .map((x) => ({ field: x.field, newValue: x.value }))
  if (next.roomPartId && next.roomPartId !== selectedRepairPartId(repair, list))
    changes.push({ field: "roomPartId", newValue: next.roomPartId })
  return post(endpoints.corrections, {
    targetKind: REPAIR_CASE,
    targetId: repair.id,
    changes,
    reason: reason.trim() || null,
  })
}

// 지불 [고치기](06 4-6 고치기 줄, MONEY-2·REP-7, #668): 칸은 amount(0 이상 정수)·paidOn(yyyy-MM-dd).
// 수리 건 고치기와 같이 창에 채워 둔 값(확인 전 고친 내용이 있으면 그 값)에서 바꾼 칸만 보내요
export function paymentEditRequest(
  payment: { id: string; amount: number; paidOn?: string },
  list: readonly C[],
  next: { amount: number; paidOn: string },
  reason: string,
  // 정산 송금도 칸이 같아요(amount·paidOn, 06 4-6 고치기 줄)
  targetKind: typeof PAYMENT | SettlementTransferKind = PAYMENT,
): RecordRequest {
  const changes = [
    {
      field: "amount",
      label: AMOUNT_FIELD,
      now: String(payment.amount),
      value: String(next.amount),
      newValue: next.amount,
    },
    {
      field: "paidOn",
      label: PAID_ON_FIELD,
      now: payment.paidOn ?? "",
      value: next.paidOn,
      newValue: next.paidOn,
    },
  ]
    .filter(
      (x) => x.value !== String(pendingValue([...list], x.label) ?? x.now),
    )
    .map((x) => ({ field: x.field, newValue: x.newValue }))
  return post(endpoints.corrections, {
    targetKind,
    targetId: payment.id,
    changes,
    reason: reason.trim() || null,
  })
}
