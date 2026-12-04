import { endpoints } from "./endpoints"
import type { HttpRequest } from "./http-client"

// 다시 공유 미리보기(06 4-3 GET /api/rooms/{id}/resume-sharing/preview, CONS-3h, #314).
// 그만둔 뒤 내가 남긴 새 하자·진행 상황과 사진 가운데 지금 지워지지 않은 것의 수예요.
// recordCount는 다시 공유 요청(seenRecordCount)에 그대로 돌려보내요. 그사이 늘면 서버가 VERSION_CONFLICT로 거절해요
export interface ResumeSharingPreview {
  since: string
  newRepairCases: number
  progressNotes: number
  photos: number
  recordCount: number
  // 정산 완료 뒤면 다시 공유해도 보기만 해요(CONS-3i)
  settled: boolean
}

export interface SharingApi {
  preview(roomId: string): Promise<ResumeSharingPreview>
}

export function createHttpSharing(request: HttpRequest): SharingApi {
  return {
    preview: (roomId) =>
      request<ResumeSharingPreview>("GET", endpoints.resumePreview(roomId)),
  }
}

// 공유 그만두기 확인 창의 문구(03 B "공유 그만두기", 06 S-09). "법에 따라"·"증거"·"철회할 수 없는"은 쓰지 않아요
export const STOP_SHARING_TEXT = {
  stops:
    "앞으로 남기는 기록은 상대에게 보이지 않아요. 보낸 링크는 닫히고, 기다리던 확인 요청도 닫혀요. 다만 아직 유효한 거주 종료 요청은 그대로예요. 정산 끝내기는 다시 공유한 뒤에 할 수 있어요.",
  keeps:
    "지금까지 함께 본 기록은 상대도 함께 남긴 기록이라 보관 기간까지 상대에게 보여요. 상대가 내려받은 파일은 상대가 가져요.",
  continues:
    "이 호실 기록 보기·내려받기, 나만 보는 기록(진행 상황·새 하자·사진), [이사했어요]와 거주 종료 요청은 계속할 수 있어요. 돈 기록은 다시 공유한 뒤에 남겨요.",
  again:
    "다시 함께 쓰려면 [다시 공유하기]로 다시 동의하면 돼요. 초대는 필요 없어요.",
} as const

// 미리보기 한 줄(03 6-2 "다시 공유할 때", 08 "다시 공유하기"). 0인 칸은 빼요
export function resumePreviewLine(p: ResumeSharingPreview): string {
  const parts = [
    p.newRepairCases > 0 ? `새 하자 ${p.newRepairCases}건` : "",
    p.progressNotes > 0 ? `진행 상황 ${p.progressNotes}건` : "",
    p.photos > 0 ? `사진 ${p.photos}장` : "",
  ].filter(Boolean)
  return parts.length === 0
    ? "그만둔 동안 남긴 기록이 없어요."
    : `그만둔 동안 남긴 ${parts.join(", ")}이 보여요.`
}

export const RESUME_SETTLED_TEXT =
  "기록을 서로 볼 수만 있어요. 서비스 안에서 확인이나 정산을 새로 남길 수는 없어요."

// 미리보기 뒤 내 기록이 바뀌어 서버가 거절했을 때(VERSION_CONFLICT) 새 미리보기와 함께 보여요
export const RESUME_PREVIEW_CHANGED =
  "그사이 남긴 기록이 바뀌었어요. 새로 보이는 기록을 확인하고 다시 눌러 주세요."
