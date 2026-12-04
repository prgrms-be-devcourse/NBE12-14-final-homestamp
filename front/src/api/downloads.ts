import { endpoints } from "./endpoints"
import type { HttpRequest } from "./http-client"
import {
  getInspection,
  type InspectionDetailBody,
} from "./http-inspection-view"
import type { RepairCaseDetailBody } from "./http-repair-view"
import { getRoomDetail, type RoomDetailBody } from "./http-rooms"
import {
  getRoomSettlement,
  type SettlementDetailBody,
} from "./http-settlement-view"

// 내려받기(S-19, DL-1)에 쓰는 서버 모양. 칸 이름은 백엔드 RoomDownload·ViewUrlsResponse와 같아요(06 4장, 4-5).
type Side = "TENANT" | "LANDLORD"
interface Target {
  kind: string
  id: string
}
// 기록.json 안의 사진 한 장. 지운 사진은 file이 null이고 erased에 흔적이 있어요(불변식 16).
// 사유는 회원 화면·링크와 같은 값이고, 다른 사람의 요청(THIRD_PARTY)이면 side가 null이에요(#691)
export interface RecordPhotoBody {
  photoId: string
  file: string | null
  sha256: string
  uploadedBy: Side | null
  target: Target | null
  createdAt: string
  erased: {
    side: Side | null
    at: string
    reason: "PRIVACY" | "WITHDRAWAL" | "THIRD_PARTY"
  } | null
}
// 기록.json의 행동 한 줄(RoomDownload.RecordAction). 사진 지문은 payload가 아니라 photos에 있어요
export interface RecordActionBody {
  id: string
  at: string
  type: string
  side: Side | null
  target: Target | null
  reason: string | null
  payload: Record<string, unknown> | null
  photos: { photoId: string; sha256: string; file: string | null }[]
}
// 같이 확인하기 전인 고친 내용(RoomDownload.PendingCorrection, 03 G)
export interface PendingCorrectionBody {
  id: string
  target: Target | null
  field: string
  newValue: unknown
  requestedBy: Side
  reason: string | null
  createdAt: string
  status: "WAITING" | "REJECTED" | "UNCONFIRMED"
  answer: string | null
  answerReason: string | null
  answeredAt: string | null
}
// 기록.json 내용 그대로. 화면은 고치지 않고 그대로 파일로 써요
export interface RecordFileBody {
  format: string
  exportedAt: string
  notice: string
  mySide: Side
  roomStatus: string
  actions: RecordActionBody[]
  photos: RecordPhotoBody[]
  pendingCorrections: PendingCorrectionBody[]
}
// GET /api/rooms/{id}/download
export interface RoomDownloadBody {
  record: RecordFileBody
  // 받을 사진 ID를 50장씩 묶은 것(지운 사진 빠짐)
  photoBatches: string[][]
  photoCount: number
}
// POST /api/photos/view-urls 한 줄. 받는 도중 지워진 사진은 url 대신 erased가 와요
export interface PhotoUrlBody {
  photoId: string
  url: string | null
  expiresAt: string | null
  erased: { side: Side | null; at: string; reason?: string } | null
}

// 읽어보기.html의 보고서 내용(제목·설명·금액·부위 이름). 기록.json에는 이 글들이 없어 화면이 쓰는 조회 API로 함께 받아요.
// 기준은 늘 기록.json이고 이 내용은 사람이 읽기 쉽게 보여 주기만 해요. 받지 못한 칸은 비워 두고 그 부분만 빼고 그려요
export interface ReadmeReport {
  room: RoomDetailBody | null
  repairs: RepairCaseDetailBody[]
  inspections: InspectionDetailBody[]
  settlement: SettlementDetailBody | null
}

export interface DownloadsApi {
  // 내려받기 목록(기록.json 내용 + 사진 묶음)
  get(roomId: string): Promise<RoomDownloadBody>
  // 한 묶음(1~50장)의 원본 5분 주소. 요청한 순서대로 와요
  originalUrls(photoIds: readonly string[]): Promise<PhotoUrlBody[]>
  // 읽어보기 보고서 내용. 수리 건·점검은 기록에 남은 행동의 대상으로 찾아요(공유를 그만둔 뒤에도 같은 범위)
  report(roomId: string, record: RecordFileBody): Promise<ReadmeReport>
}

// 하나를 받지 못해도 나머지로 보고서를 만들어요(내려받기 자체는 멈추지 않음)
const orNull = <T>(p: Promise<T>) => p.catch(() => null)
const targetIds = (record: RecordFileBody, kind: string) => [
  ...new Set(
    record.actions
      .filter((a) => a.target?.kind === kind)
      .map((a) => a.target!.id),
  ),
]

export function createHttpDownloads(request: HttpRequest): DownloadsApi {
  return {
    get: (roomId) =>
      request<RoomDownloadBody>("GET", endpoints.roomDownload(roomId)),
    report: async (roomId, record) => {
      const [room, repairs, inspections, settlement] = await Promise.all([
        orNull(getRoomDetail(request, roomId)),
        Promise.all(
          targetIds(record, "REPAIR_CASE").map((id) =>
            orNull(
              request<RepairCaseDetailBody>("GET", endpoints.repairCase(id)),
            ),
          ),
        ),
        Promise.all(
          targetIds(record, "INSPECTION").map((id) =>
            orNull(getInspection(request, id)),
          ),
        ),
        orNull(getRoomSettlement(request, roomId)),
      ])
      return {
        room,
        repairs: repairs.filter((r) => r !== null),
        inspections: inspections.filter((i) => i !== null),
        settlement,
      }
    },
    // 조회라 멱등 키를 붙이지 않아요(06 4-5: Idempotency-Key 대상 아님)
    originalUrls: async (photoIds) =>
      (
        await request<{ items: PhotoUrlBody[] }>(
          "POST",
          endpoints.photoViewUrls,
          { body: { photoIds, variant: "ORIGINAL" }, idempotent: false },
        )
      ).items,
  }
}
