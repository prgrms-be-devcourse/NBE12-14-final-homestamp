// 사진 제출 전 개인정보 확인(06 PHO-4·PHO-4a, 03 "잘못 올린 사진", F-3).
// 고른 사진이 있으면 그 사진을 다시 보여 주고 한 번 묻고, 체크하지 않으면 입력 창 틀(FormDialog·ActionDialog)이
// 보내지 않아요(주민등록번호 확인과 같은 자리). 저장하는 값은 없어요(06 PHO-4 "화면, 저장 없음")
import {
  PHOTO_PRIVACY_FIELD,
  PHOTO_PRIVACY_QUESTION,
} from "@/lib/photo-privacy-check"

export function PhotoPrivacyCheck({
  photos = [],
  count = photos.length,
  preview = true,
}: {
  // 다시 보여 줄 사진(고른 사진의 화면 주소)
  photos?: readonly string[]
  // 미리 보기 없이 고른 장수만 알 때(가린 사본 파일 등)
  count?: number
  // 사진 칸이 이미 미리 보기를 그리면 false
  preview?: boolean
}) {
  if (!count) return null
  return (
    // 고른 사진이 바뀌면(더하기·빼기·바꾸기, 장수가 같아도) 체크를 다시 받아요
    <fieldset
      key={`${count}:${photosKey(photos)}`}
      className="field photo-privacy-check"
    >
      {preview && photos.length > 0 && (
        <div className="preview-grid" aria-label="올릴 사진 다시 보기">
          {photos.map((p, i) => (
            <img key={i} src={p} alt={`올릴 사진 ${i + 1}`} />
          ))}
        </div>
      )}
      <p className="m-0 text-sm">{PHOTO_PRIVACY_QUESTION}</p>
      <label className="flex items-center gap-2 text-sm font-semibold">
        <input type="checkbox" name={PHOTO_PRIVACY_FIELD} value="1" />
        확인했어요
      </label>
    </fieldset>
  )
}

// 고른 사진 묶음을 가리키는 짧은 값(사진 주소 글자의 간단한 해시). 사진이 바뀌면 달라져요
function photosKey(photos: readonly string[]) {
  let h = 0
  for (const p of photos)
    for (let i = 0; i < p.length; i += Math.max(1, Math.floor(p.length / 256)))
      h = (h * 31 + p.charCodeAt(i)) | 0
  return h.toString(36)
}
