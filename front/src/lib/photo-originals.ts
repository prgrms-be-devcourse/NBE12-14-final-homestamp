// 사진 확대 보기의 원본(06 PHO-2 "누르면 원본으로 보기", F-9).
// 화면 모델의 사진은 썸네일 주소 글자뿐이라, 썸네일 주소를 받을 때 그 사진 ID를 함께 기억해 두고
// 확대할 때 그 ID로 기존 POST /api/photos/view-urls(variant ORIGINAL)를 불러요. 볼 수 있는지는 서버가 정하고
// (지운 사진 · 다른 호실 · 공유 중단 · 가린 사본의 원래 사진은 서버가 주지 않음) 화면은 받은 주소만 써요.
// 목업·이전 기록처럼 ID를 모르는 사진은 지금처럼 썸네일 그대로예요
const photoIdByThumb = new Map<string, string>()
const KEEP = 2000

export function rememberThumb(url: string, photoId: string) {
  if (photoIdByThumb.size >= KEEP) {
    const first = photoIdByThumb.keys().next().value
    if (first !== undefined) photoIdByThumb.delete(first)
  }
  photoIdByThumb.set(url, photoId)
}

export const photoIdOfThumb = (url: string | undefined) =>
  url ? photoIdByThumb.get(url) : undefined

// 받은 원본 주소가 아직 쓸 만한가(만료 30초 전까지, 06 0-1 photo.url.short)
export const originalUsable = (
  o: { url: string; expiresAt: string | null } | undefined,
  now = Date.now(),
) => Boolean(o && (!o.expiresAt || Date.parse(o.expiresAt) - now > 30_000))
