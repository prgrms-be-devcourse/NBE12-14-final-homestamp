import { endpoints } from "@/api/endpoints"
import {
  notInSpec,
  post,
  postWithPhotos,
  type RecordRequest,
} from "@/api/records"
import type { FactCorrection, Role } from "@/data/demo"
import { pendingValue } from "@/lib/corrections"

// 수리 건 고친 내용의 요청 본문(06 4-6 고치기 줄, REP-7, #345). 화면(repair-records)은 이 함수로만 요청을 만들어요.
// 목업은 요청 모양과 상관없이 화면 규칙(lib/repair-rules)으로 처리하고, HTTP는 이 본문을 그대로 보내요.
type C = FactCorrection<string | number>

const REPAIR_CASE = "REPAIR_CASE"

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

// [사진 더해서 다시 요청] {description, uploadTickets}(보충과 같은 모양). 근거 사진은 보내기 전에 호실 업로드 표로 올려요(api/photo-uploads)
export function resubmitRequest(
  correctionId: string,
  data: { text: string; photos: readonly string[] },
): RecordRequest {
  const path = endpoints.correctionAction(correctionId, "resubmit")
  const body = { description: data.text.trim() || null }
  return data.photos.length
    ? postWithPhotos(path, body, data.photos)
    : post(path, { ...body, uploadTickets: [] })
}

// [모두 확인]: 화면에 보인, 내가 답할 확인 전 고친 내용 목록과 앞모습 번호(다르면 VERSION_CONFLICT)
export function acceptAllRequest(
  repairId: string,
  list: readonly C[],
  role: Role,
  seenVersionNo: number,
): RecordRequest {
  return post(endpoints.acceptAllCorrections, {
    targetKind: REPAIR_CASE,
    targetId: repairId,
    seenVersionNo,
    correctionIds: list
      .filter((c) => c.status === "확인 대기" && c.by !== role)
      .map((c) => c.id),
  })
}

// [고치기] {targetKind, targetId, changes, reason}: 창에 채워 둔 값(확인 전 고친 내용이 있으면 그 값)에서 바꾼 칸만 보내요.
// 부위는 서버가 부위 ID를 받는데 고치기 창이 아직 호실 부위 목록(ID)으로 고르지 않아 보내지 않아요
export function editRequest(
  repair: { id: string; title: string; description: string },
  list: readonly C[],
  next: { title: string; description: string },
  reason: string,
  zoneChanged: boolean,
): RecordRequest {
  if (zoneChanged) return notInSpec("부위 고치기(호실 부위 목록으로 고르기 전)")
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
  return post(endpoints.corrections, {
    targetKind: REPAIR_CASE,
    targetId: repair.id,
    changes,
    reason: reason.trim() || null,
  })
}
