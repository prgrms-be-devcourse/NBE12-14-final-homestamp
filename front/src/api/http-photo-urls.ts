import { rememberThumb } from "@/lib/photo-originals"
import { endpoints } from "./endpoints"
import { ApiError } from "./errors"
import type { HttpRequest } from "./http-client"

// 한 번에 받는 사진 주소(06 0-1 photo.url.batch.max)
const PHOTO_URL_BATCH = 50
// 사진 썸네일 주소를 받아요(06 4-5 view-urls, 조회라 멱등 키 없음). 받지 못해도 상세는 보여요(사진만 "불러오지 못함").
// 수리 건 상세와 점검 상세가 같이 써요(#366·#733)
export async function thumbUrls(
  request: HttpRequest,
  ids: readonly string[],
): Promise<Map<string, string>> {
  const urls = new Map<string, string>()
  for (let i = 0; i < ids.length; i += PHOTO_URL_BATCH) {
    const photoIds = ids.slice(i, i + PHOTO_URL_BATCH)
    try {
      const { items } = await request<{
        items: { photoId: string; url: string | null }[]
      }>("POST", endpoints.photoViewUrls, {
        body: { photoIds, variant: "THUMB" },
        idempotent: false,
      })
      for (const it of items)
        if (it.url) {
          urls.set(it.photoId, it.url)
          // 확대 보기에서 원본을 받을 때 쓸 사진 ID(F-9)
          rememberThumb(it.url, it.photoId)
        }
    } catch (e) {
      // 로그인이 풀린 것(재발급까지 실패한 401)은 상세 오류로 알려요. 그 밖의 실패는 그 사진만 "불러오지 못함"으로 두고 다음 묶음을 받아요(#371 리뷰)
      if (e instanceof ApiError && e.status === 401) throw e
    }
  }
  return urls
}
