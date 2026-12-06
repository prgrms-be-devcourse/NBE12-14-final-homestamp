import { useRef, useState, type FormEvent, type ReactNode } from "react"
import { Button } from "@/components/ui/button"
import {
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { hasResidentId, RESIDENT_ID_MESSAGE } from "@/lib/service-rules"
import type { FieldText } from "@/lib/record-commands"
import {
  PHOTO_PRIVACY_MESSAGE,
  photoPrivacyPending,
} from "@/lib/photo-privacy-check"

// 입력 창 하나의 틀: 제목 · (선택 설명) · 칸 · 오류 한 줄 · [취소][보내기].
// 모든 창이 같이 거치는 확인(주민등록번호 금지)은 여기서 하고, 나머지 확인과 보내기는 각 창이 해요.
// 창 바깥(Dialog)은 App이 하나만 두고, 이 틀이 그 안을 채워요.
export function FormDialog({
  title,
  description,
  error,
  onError,
  onSubmit,
  onCancel,
  submitLabel = "기록 남기기",
  cancelLabel = "취소",
  submitDisabled,
  footer = true,
  children,
}: {
  title: ReactNode
  description?: ReactNode
  error: string
  onError: (message: string) => void
  // 보내기를 기다릴 수 있게 Promise를 돌려주면, 끝날 때까지 [보내기]를 막아 같은 내용을 두 번 보내지 않아요
  onSubmit?: (text: FieldText, form: FormData) => void | Promise<unknown>
  onCancel: () => void
  submitLabel?: string
  cancelLabel?: string
  submitDisabled?: boolean
  footer?: boolean
  children: ReactNode
}) {
  // 상태는 다음 그리기 전까지 바뀌지 않아 빠른 두 번 누름을 못 막으니, 바로 바뀌는 ref로도 막아요
  const sending = useRef(false)
  const [pending, setPending] = useState(false)
  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    if (sending.current) return
    const f = new FormData(e.currentTarget)
    if (
      Array.from(f.values()).some(
        (v) => typeof v === "string" && hasResidentId(v),
      )
    ) {
      onError(RESIDENT_ID_MESSAGE)
      return
    }
    if (photoPrivacyPending(e.currentTarget)) {
      onError(PHOTO_PRIVACY_MESSAGE)
      return
    }
    const result = onSubmit?.((key) => String(f.get(key) || "").trim(), f)
    if (!(result instanceof Promise)) return
    sending.current = true
    setPending(true)
    // 오류 표시는 각 창 책임이에요(자기 .catch에서 setError). 여기서는 거부를 삼키고 버튼만 다시 풀어요.
    // 그래서 창이 .catch를 빠뜨리면 오류가 화면에도 콘솔에도 나오지 않아요
    result
      .catch(() => {})
      .finally(() => {
        sending.current = false
        setPending(false)
      })
  }
  return (
    <>
      <DialogHeader>
        <DialogTitle>{title}</DialogTitle>
        {description && <DialogDescription>{description}</DialogDescription>}
      </DialogHeader>
      <form onSubmit={submit} className="modal-form">
        {children}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        {footer && (
          <div className="modal-footer">
            <Button type="button" variant="outline" onClick={onCancel}>
              {cancelLabel}
            </Button>
            <Button type="submit" disabled={submitDisabled || pending}>
              {submitLabel}
            </Button>
          </div>
        )}
      </form>
    </>
  )
}
