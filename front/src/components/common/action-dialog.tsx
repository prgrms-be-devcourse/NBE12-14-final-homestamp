import { useRef, useState, type FormEvent, type ReactNode } from "react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { hasResidentId, RESIDENT_ID_MESSAGE } from "@/lib/service-rules"
import {
  PHOTO_PRIVACY_MESSAGE,
  photoPrivacyPending,
} from "@/lib/photo-privacy-check"

interface Props {
  open: boolean
  title: string
  description?: string
  submitLabel?: string
  submitVariant?: "default" | "destructive"
  // 이미 열린 Dialog 안에서 쓸 때: 중첩 Dialog·중첩 form 없이 인라인 확인 패널로 그려요
  inline?: boolean
  // 꼭 골라야 하는 값이 비어 있으면 보내기 버튼을 막아요(예: 수리 완료 확인의 하자 인정, F-6)
  submitDisabled?: boolean
  // 이미 풀린 오류 문구(예: 사진을 고른 뒤의 "사진 1장 이상"). 창이 들고 있는 오류가 이 문구면 보이지 않아요.
  // 다시 풀리지 않으면(사진을 모두 빼면) 그대로 다시 보여요. 다른 오류에는 영향이 없어요
  resolvedError?: string
  onClose: () => void
  // 오류 문구를 돌려주면 창에 보여요. API를 부르는 행동은 Promise를 돌려줘도 돼요.
  onSubmit: (form: FormData) => string | void | Promise<string | void>
  children: ReactNode
}
export function ActionDialog({
  open,
  title,
  description,
  submitLabel = "기록 남기기",
  submitVariant = "default",
  inline = false,
  submitDisabled = false,
  resolvedError,
  onClose,
  onSubmit,
  children,
}: Props) {
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  const shownError = error && error !== resolvedError ? error : ""
  const inlineRef = useRef<HTMLDivElement>(null)

  async function runForm(form: FormData, root?: ParentNode | null) {
    if (busy) return
    if (
      Array.from(form.values()).some(
        (v) => typeof v === "string" && hasResidentId(v),
      )
    ) {
      setError(RESIDENT_ID_MESSAGE)
      return
    }
    // 고른 사진의 개인정보 확인을 체크하지 않으면 보내지 않아요(PHO-4a)
    if (photoPrivacyPending(root)) {
      setError(PHOTO_PRIVACY_MESSAGE)
      return
    }
    setBusy(true)
    let result: string | void
    try {
      result = await onSubmit(form)
    } finally {
      setBusy(false)
    }
    if (result) setError(result)
    else {
      setError("")
      onClose()
    }
  }

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    await runForm(new FormData(e.currentTarget), e.currentTarget)
  }

  async function submitInline() {
    const form = new FormData()
    const fields = inlineRef.current?.querySelectorAll<
      HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement
    >("input[name], textarea[name], select[name]")
    fields?.forEach((el) => {
      if (el.disabled) return
      if (
        el instanceof HTMLInputElement &&
        (el.type === "checkbox" || el.type === "radio")
      ) {
        if (el.checked) form.append(el.name, el.value)
        return
      }
      form.append(el.name, el.value)
    })
    await runForm(form, inlineRef.current)
  }

  if (inline) {
    if (!open) return null
    return (
      <div
        ref={inlineRef}
        role="region"
        aria-label={title}
        className="mt-3 space-y-3 rounded-[14px] border border-line bg-soft/70 p-4"
      >
        <div className="space-y-1">
          <h3 className="m-0 text-base font-bold text-ink">{title}</h3>
          {description && <p className="m-0 text-sm text-sub">{description}</p>}
        </div>
        <div className="modal-form">
          {children}
          {shownError && (
            <p role="alert" className="form-error">
              {shownError}
            </p>
          )}
          <div className="modal-footer">
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setError("")
                onClose()
              }}
            >
              취소
            </Button>
            <Button
              type="button"
              variant={submitVariant}
              disabled={busy || submitDisabled}
              onClick={submitInline}
            >
              {submitLabel}
            </Button>
          </div>
        </div>
      </div>
    )
  }

  return (
    <Dialog
      open={open}
      onOpenChange={(v) => {
        if (!v) {
          setError("")
          onClose()
        }
      }}
    >
      <DialogContent className="app-dialog">
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          {description && <DialogDescription>{description}</DialogDescription>}
        </DialogHeader>
        <form className="modal-form" onSubmit={submit}>
          {children}
          {shownError && (
            <p role="alert" className="form-error">
              {shownError}
            </p>
          )}
          <div className="modal-footer">
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setError("")
                onClose()
              }}
            >
              취소
            </Button>
            <Button
              type="submit"
              variant={submitVariant}
              disabled={busy || submitDisabled}
            >
              {submitLabel}
            </Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  )
}
