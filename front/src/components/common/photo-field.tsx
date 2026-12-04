import { useId, useRef } from "react"
import { Camera, X } from "lucide-react"
import { Button } from "@/components/ui/button"
import { readPhotos } from "@/lib/photos"
import { PhotoPrivacyCheck } from "@/components/common/photo-privacy-check"

// 한 번에 올리는 사진 수(lib/photos readPhotos·서버 upload.batch.max와 같은 값)
const MAX_PHOTOS = 10

type ErrorUpdate = string | ((prev: string) => string)

// 사진 칸(하자 등록 · 점검 · 수리 후 기록 · 진행 상황 · 사진 추가). 사진 읽기는 lib/photos(수리 건 사진 추가와 같은 규칙).
// 서버가 생기면 업로드 표(PHO-1)로 바뀌는 곳이에요.
// 브라우저 기본 파일 칸("파일 선택 · 선택된 파일 없음")은 보이지 않게 두고, 칸 전체(label)를 누르거나 Tab으로 와서 Enter·Space로 골라요.
// 입력은 화면 읽기 프로그램·키보드가 그대로 쓰도록 DOM에 남겨요(sr-only, accept·multiple 그대로)
export function PhotoField({
  label,
  required,
  photos,
  onChange,
  onError,
  requiredMessage,
}: {
  label: string
  required: boolean
  photos: string[]
  onChange: (photos: string[]) => void
  // 폼의 오류 상태 setter(useState). 사진을 제대로 고르면 사진 오류만 지우고 다른 오류(부위·제목·서버 실패)는 그대로 둬요
  onError: (update: ErrorUpdate) => void
  // 폼이 "사진 1장 이상"으로 막을 때 쓰는 문구. 사진을 고르면 이 문구만 지워요
  requiredMessage?: string
}) {
  // 칸마다 고유한 ID(한 화면에 사진 칸이 둘이어도 label이 제 입력을 열어요. 창 안의 창 등)
  const inputId = useId()
  const countId = `${inputId}-count`
  // 이 칸이 낸 읽기 오류(형식·크기·장 수). 다음에 제대로 고르면 지워요
  const ownError = useRef("")
  const full = photos.length >= MAX_PHOTOS
  const upload = (files: FileList | null) => {
    if (!files || !files.length) return
    readPhotos(files, photos.length)
      .then((p) => {
        onChange([...photos, ...p])
        const resolved = [requiredMessage, ownError.current].filter(Boolean)
        ownError.current = ""
        onError((prev) => (resolved.includes(prev) ? "" : prev))
      })
      .catch((e) => {
        const message =
          e instanceof Error
            ? e.message
            : "사진을 읽을 수 없어요. 다른 사진을 선택해 주세요."
        ownError.current = message
        onError(message)
      })
  }
  return (
    <div className="field">
      <label htmlFor={inputId}>
        {label} <span>{required ? "필수 · 1~10장" : "선택 · 최대 10장"}</span>
      </label>
      <label
        className="upload-zone"
        htmlFor={inputId}
        data-full={full || undefined}
      >
        <Camera size={25} aria-hidden />
        <strong>
          {full
            ? "사진을 10장까지 골랐어요"
            : photos.length
              ? "사진 더 추가하기"
              : "사진을 선택하거나 촬영해 주세요"}
        </strong>
        <small>
          {full
            ? "더 넣으려면 아래에서 사진을 빼 주세요"
            : "JPEG, PNG, WebP · 장당 10MB 이하"}
        </small>
        {/* 보이는 칸이 아니라 공통 Input(넓이·높이 고정)을 쓰지 않아요. sr-only로 1px만 두고 초점은 칸 테로 보여요 */}
        <input
          id={inputId}
          type="file"
          accept="image/jpeg,image/png,image/webp"
          multiple
          disabled={full}
          className="sr-only"
          aria-describedby={countId}
          onChange={(e) => {
            upload(e.target.files)
            // 뺀 사진을 다시 고를 수 있게 비워 둬요(같은 파일이면 change가 다시 오지 않아요)
            e.target.value = ""
          }}
        />
      </label>
      <small id={countId} className="muted" aria-live="polite">
        {/* 고른 뒤에는 얼굴·이름·주소를 바로 아래 개인정보 확인(체크 필수)이 물어서 그 말은 한 번만 둬요 */}
        {photos.length
          ? `${photos.length}/${MAX_PHOTOS}장 선택됨 · 계약서·신분증·통장 사진은 올리지 마세요.`
          : "아직 고른 사진이 없어요 · 계약서·신분증·통장 사진은 올리지 마세요. 얼굴·우편물도 확인해 주세요."}
      </small>
      <div className="preview-grid">
        {photos.map((p, i) => (
          <div key={i}>
            <img src={p} alt={`첨부 사진 ${i + 1}`} />
            <Button
              type="button"
              variant="secondary"
              size="icon-xs"
              aria-label={`첨부 사진 ${i + 1} 제외`}
              onClick={() => onChange(photos.filter((_, n) => n !== i))}
            >
              <X />
            </Button>
          </div>
        ))}
      </div>
      <PhotoPrivacyCheck photos={photos} preview={false} />
    </div>
  )
}
