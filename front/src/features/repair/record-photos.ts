import type { Repair } from "@/data/demo"
import { isHidden } from "@/lib/repair-rules"
import { maskOf } from "@/lib/photo-privacy"

// 정산 완료·합류 전 기록도 서버가 지우기를 준 내 수리 전·후 사진은 지울 수 있어요(PHO-5c, #779).
export const hasErasablePhoto = (r: Repair) =>
  Object.values(r.serverPhotos ?? {}).some(
    (photo) => photo.mine && photo.availableActions.includes("erase"),
  )

// 잘못 올린 사진(PHO-9): 지우지 않고 흐리게 맨 뒤에 보여요.
export const splitWrong = <T>(photos: T[], wrong?: number[]) => ({
  main: photos.filter((_, n) => !wrong?.includes(n)),
  wrong: photos.filter((_, n) => wrong?.includes(n)),
})
// 링크 화면에 보일 사진만 고릅니다. 올린 사람만 자기 사진을 숨길 수 있어요.
export const visibleBefore = (r: Repair) =>
  r.photos.filter((_, i) => !isHidden(r, `b:${i}`))
// 수리 전 사진: 잘못 올린 사진은 흐리게 맨 뒤로(링크 화면에서는 숨긴 사진 제외)
export function beforePhotos(r: Repair, guest?: boolean) {
  const list = r.photos
    .map((src, n) => ({ src, n }))
    .filter((x) => !guest || !isHidden(r, `b:${x.n}`))
  const main = list.filter(({ n }) => !r.wrongPhotos?.includes(n))
  const wrong = list.filter(({ n }) => r.wrongPhotos?.includes(n))
  return {
    main: main.map(({ src }) => src),
    wrong: wrong.map(({ src }) => src),
    wrongMasks: wrong.map(({ n }) => maskOf(r, `b:${n}`)),
    mainRedacted: main.map(({ n }) => r.serverPhotos?.[`b:${n}`]?.redacted),
  }
}
export const visibleAfter = (r: Repair, recordId: string, photos: string[]) =>
  photos.filter((_, i) => !isHidden(r, `a:${recordId}:${i}`))
