import type { RepairCasesApi } from "./repair-cases"
import { notConnected } from "./connected"
import { endpoints } from "./endpoints"
import { thumbUrls } from "./http-photo-view"
import type { HttpRequest } from "./http-client"
import {
  causeBasisCode,
  photoIdsOf,
  repairFromDetail,
  repairFromListItem,
  type RepairCaseDetailBody,
  type RepairCaseListItemBody,
  type RepairCasePageBody,
} from "./http-repair-view"
import { createHttpPhotoUploads, type PhotoUploadsApi } from "./photo-uploads"
import type { Repair } from "@/data/demo"
import type { RoomPart } from "@/lib/room-parts"

// 수리 건 API의 HTTP 구현(06 4-6). 상태를 바꾸는 요청은 http-client가 Idempotency-Key를 붙여요.
// 응답은 http-repair-view가 서버 모양(RepairCaseDetail)을 화면 모델로 바꿔요.
// 사진을 고른 행동은 먼저 사진을 올려 업로드 표를 받고(photo-uploads, PHO-1) 그 표를 본문에 넣어요(#366).

// 호실의 수리 건 목록(GET /api/rooms/{id}/repair-cases, 06 4-6)을 끝까지 받아 화면 모델로 바꿔요. 새것부터예요.
// asOf는 이 목록의 기준 시각(공유를 그만둔 뒤 보이는 범위를 고정한 시각, 없으면 null)이에요. 첫 쪽 값을 써요.
// 호실 상세의 asOf와 따로 계산되니(06 4-6) 목록 화면은 이 값을 써요
const REPAIR_PAGE_SIZE = 100
export interface RepairList {
  asOf: string | null
  items: Repair[]
}
// parts: 호실 부위 목록(06 4-3). 줄의 roomPartId로 구역을 찾아요(#916). 받지 못하면 서버의 partName만 써요
export async function listAllRepairs(
  request: HttpRequest,
  roomId: string,
  parts?: Promise<readonly RoomPart[] | undefined>,
): Promise<RepairList> {
  const bodies: RepairCaseListItemBody[] = []
  const seen = new Set<string>()
  let asOf: string | null | undefined
  let cursor: string | null = null
  do {
    const page: RepairCasePageBody = await request<RepairCasePageBody>(
      "GET",
      endpoints.repairCasePage(roomId, REPAIR_PAGE_SIZE, cursor ?? undefined),
    )
    // 탈퇴한 상대 등으로 서버가 asOf를 비워 보낼 수 있어요(null·없음 모두 "기준 없음")
    if (asOf === undefined) asOf = page.asOf ?? null
    bodies.push(...page.items)
    cursor = page.nextCursor
    // 같은 커서가 다시 오면(서버 오류) 끝없이 받지 않고 멈춰요
    if (cursor && seen.has(cursor))
      throw new Error("수리 건 목록을 끝까지 받지 못했어요.")
    if (cursor) seen.add(cursor)
  } while (cursor)
  // 대표 사진 썸네일 주소는 다 받은 뒤 한 번에 받아요(묶음 크기는 thumbUrls가 나눠요)
  const [urls, partList] = await Promise.all([
    thumbUrls(
      request,
      bodies.flatMap((b) => (b.coverPhotoId ? [b.coverPhotoId] : [])),
    ),
    parts?.catch(() => undefined),
  ])
  return {
    asOf: asOf ?? null,
    items: bodies.map((b) => repairFromListItem(b, roomId, urls, partList)),
  }
}

// partsOf: 호실 부위 목록. 목록을 받지 못해도 서버의 partName으로 상세를 보여요.
export function createHttpRepairCases(
  request: HttpRequest,
  photoUploads: PhotoUploadsApi = createHttpPhotoUploads(request),
  partsOf?: (roomId: string) => Promise<RoomPart[]>,
): RepairCasesApi {
  // 수리 건 → 호실. 업로드 표는 호실마다 받아서(06 4-5) 상세를 받을 때 기억해 둬요
  const roomOf = new Map<string, string>()
  const body = async (id: string) => {
    const b = await request<RepairCaseDetailBody>(
      "GET",
      endpoints.repairCase(id),
    )
    roomOf.set(id, b.roomRecordId)
    return b
  }
  const detail = async (id: string) => {
    const b = await body(id)
    const parts = await partsOf?.(b.roomRecordId).catch(() => undefined)
    return repairFromDetail(b, await thumbUrls(request, photoIdsOf(b)), parts)
  }
  // 고른 사진을 올리고 업로드 표를 돌려줘요. 사진이 없으면 빈 목록
  const ticketsOf = async (id: string, photos: readonly string[] = []) => {
    if (!photos.length) return []
    const roomId = roomOf.get(id) ?? (await body(id)).roomRecordId
    return photoUploads.upload(roomId, photos)
  }
  const act = async (
    id: string,
    action: Parameters<typeof endpoints.repairAction>[1],
    body?: unknown,
    idempotencyKey?: string,
  ) => {
    // 행동 요청 뒤에는 상세를 다시 받아 availableActions까지 새로 그려요
    await request("POST", endpoints.repairAction(id, action), {
      body,
      idempotencyKey,
    })
    return detail(id)
  }
  return {
    get: (_s, id) => detail(id),
    respond: (_s, id, b) => act(id, "respond", b),
    // 06 4-6 보충: {description, uploadTickets}
    supplement: async (_s, id, b) =>
      act(id, "supplement", {
        description: b.text,
        uploadTickets: await ticketsOf(id, b.photos),
      }),
    start: (_s, id) => act(id, "start"),
    requestClose: (_s, id) => act(id, "request-close"),
    // 하자 "맞아요"를 함께 남길 때만 본 판 번호(seenVersionNo)를 보내요(06 REP-3a)
    confirmClose: (_s, id, b) => act(id, "confirm-close", b),
    notYet: (_s, id, b) => act(id, "not-yet", b),
    closeAlone: (_s, id) => act(id, "close-alone"),
    // 다시 열기는 없앴어요(decisions 2026-11-25). 서버에 API가 없어 보내지 않아요
    reopen: () => Promise.reject(notConnected()),
    // 06 4-6 하자 등록: {roomPartId, title, description, uploadTickets, previousCaseId?}. 사진은 먼저 그 호실에 올려 업로드 표로 보내요(PHO-1).
    // 같은 곳 재발이면 이전 수리 건을 previousCaseId로 보내요(REP-5d, #918). 일반 등록에는 칸을 넣지 않아요
    create: async (_s, roomId, b, idempotencyKey) => {
      const uploadTickets = b.photos.length
        ? await photoUploads.upload(roomId, b.photos)
        : []
      const made = await request<{ id: string }>(
        "POST",
        endpoints.repairCases(roomId),
        {
          body: {
            roomPartId: b.roomPartId,
            title: b.title,
            description: b.description,
            uploadTickets,
            ...(b.recurrenceOf ? { previousCaseId: b.recurrenceOf } : {}),
          },
          idempotencyKey,
        },
      )
      return detail(made.id)
    },
    // 06 4-6 사진 추가: {uploadTickets}. 단계(수리 전·후)는 서버가 수리 시작 여부로 정해요.
    // 수리 후 기록의 제목·설명(afterRecord)은 서버에 칸이 없어 보내지 않아요(화면도 HTTP에서는 그 칸을 숨겨요)
    addPhotos: async (_s, id, b, idempotencyKey) =>
      act(
        id,
        "photos",
        { uploadTickets: await ticketsOf(id, b.photos) },
        idempotencyKey,
      ),
    // 06 4-6 원인 설명: {text, basis, expertName, previousId, uploadTickets}. 업체 이름은 EXPERT일 때만 보내요
    addCauseNote: async (_s, id, b) => {
      const basis = causeBasisCode(b.basis)
      const uploadTickets = await ticketsOf(id, b.photos)
      return act(id, "cause-notes", {
        text: b.text,
        basis,
        expertName: basis === "EXPERT" ? (b.company ?? null) : null,
        previousId: b.previousId ?? null,
        uploadTickets,
      })
    },
    // 06 4-6 진행 상황: 묻기는 본문 없음, 남기기는 {text, uploadTickets, asksCheck}, 답은 진행 상황에 {answer, reason}
    askProgress: (_s, id) => act(id, "ask-progress"),
    addProgressNote: async (_s, id, b) =>
      act(id, "progress-notes", {
        text: b.text.trim(),
        uploadTickets: await ticketsOf(id, b.photos),
        asksCheck: b.asksCheck,
      }),
    respondProgressNote: async (_s, id, noteId, b) => {
      await request("POST", endpoints.progressNoteRespond(noteId), {
        body: b.answer === "ACK" ? { answer: b.answer } : b,
      })
      return detail(id)
    },
    respondCauseNote: async (_s, id, causeId, b) => {
      await request("POST", endpoints.causeNoteRespond(causeId), { body: b })
      return detail(id)
    },
  }
}
