import { erasedPhoto, UNAVAILABLE_PHOTO } from "@/lib/photos"
import { rememberThumb } from "@/lib/photo-originals"
import { monthDay } from "@/lib/words"
import type { PhotoUrlBody } from "./downloads"
import { endpoints } from "./endpoints"
import { ApiError } from "./errors"
import type { HttpRequest } from "./http-client"
import type { ServerSide } from "./http-rooms"
import type { PhotoAction } from "./actions"

// 사진 카드(06 4-5 PhotoCard). 주소는 없고 POST /api/photos/view-urls로 따로 받아요(#366)
export interface ServerPhotoCard {
  id: string
  stage: "BEFORE" | "AFTER" | "EVIDENCE" | "BASIS" | "PROGRESS" | string
  uploadedBy: ServerSide | null
  sortOrder: number
  createdAt: string
  // 링크 열람 화면에서 숨겼는지(회원 화면에는 그대로 보여요)
  hiddenOnLink: boolean
  // 잘못 올린 사진으로 표시한 시각. 표시하지 않았으면 null
  markedWrongAt: string | null
  redactedFromPhotoId?: string | null
  erased: { side: ServerSide | null; at: string; reason: string } | null
  // 지금 이 사람이 이 사진에 할 수 있는 행동(올린 사람에게만 와요, PHO-3·9)
  availableActions: string[]
}
// 사진 ID → 썸네일 주소. 지운 사진·주소를 받지 못한 사진은 정해진 표시로 그려요(불변식 16, 대체 그림 파일 없음).
// 지운 사진은 "개인정보 때문에 지운 사진 · 측 · 시각" 흔적을 그려요(링크 화면·내려받기와 같은 말, 08 5-4)
type PhotoSource = string | NonNullable<PhotoUrlBody["erased"]>
export type PhotoUrls = ReadonlyMap<string, PhotoSource>
export function photoSrc(card: ServerPhotoCard, urls: PhotoUrls) {
  if (card.erased) return erasedPhoto(card.erased, monthDay(card.erased.at))
  const source = urls.get(card.id)
  if (!source) return UNAVAILABLE_PHOTO
  return typeof source === "string"
    ? source
    : erasedPhoto(source, monthDay(source.at))
}

export const photoErased = (card: ServerPhotoCard, urls: PhotoUrls) =>
  Boolean(card.erased) || typeof urls.get(card.id) === "object"

export const bySort = (a: ServerPhotoCard, b: ServerPhotoCard) =>
  a.sortOrder - b.sortOrder
const PHOTO_ACTIONS: readonly PhotoAction[] = [
  "hide-on-link",
  "show-on-link",
  "mark-wrong",
  "unmark-wrong",
  "erase",
]
export const photoActionsOf = (card: ServerPhotoCard) =>
  PHOTO_ACTIONS.filter((action) => card.availableActions.includes(action))

// 한 번에 받는 사진 주소(06 0-1 photo.url.batch.max)
const PHOTO_URL_BATCH = 50
// 사진 썸네일 주소를 받아요(06 4-5 view-urls, 조회라 멱등 키 없음). 받지 못해도 상세는 보여요(사진만 "불러오지 못함")
export async function thumbUrls(
  request: HttpRequest,
  ids: readonly string[],
): Promise<PhotoUrls> {
  const urls = new Map<string, PhotoSource>()
  for (let i = 0; i < ids.length; i += PHOTO_URL_BATCH) {
    const photoIds = ids.slice(i, i + PHOTO_URL_BATCH)
    try {
      const { items } = await request<{
        items: PhotoUrlBody[]
      }>("POST", endpoints.photoViewUrls, {
        body: { photoIds, variant: "THUMB" },
        idempotent: false,
      })
      for (const it of items) {
        if (it.erased) urls.set(it.photoId, it.erased)
        else if (it.url) {
          urls.set(it.photoId, it.url)
          // 확대 보기에서 원본을 받을 때 쓸 사진 ID(F-9)
          rememberThumb(it.url, it.photoId)
        }
      }
    } catch (e) {
      // 로그인이 풀린 것(재발급까지 실패한 401)은 상세 오류로 알려요. 그 밖의 실패는 그 사진만 "불러오지 못함"으로 두고 다음 묶음을 받아요(#371 리뷰)
      if (e instanceof ApiError && e.status === 401) throw e
    }
  }
  return urls
}
