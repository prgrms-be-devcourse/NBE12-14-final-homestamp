import { useState, type FormEvent, type ReactNode } from "react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { hasResidentId, RESIDENT_ID_MESSAGE } from "@/lib/service-rules"

interface Props {
  open: boolean
  title: string
  description?: string
  submitLabel?: string
  submitVariant?: "default" | "destructive"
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
  onClose,
  onSubmit,
  children,
}: Props) {
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    if (busy) return
    const form = new FormData(e.currentTarget)
    if (
      Array.from(form.values()).some(
        (v) => typeof v === "string" && hasResidentId(v),
      )
    ) {
      setError(RESIDENT_ID_MESSAGE)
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
          {error && (
            <p role="alert" className="form-error">
              {error}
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
            <Button type="submit" variant={submitVariant} disabled={busy}>
              {submitLabel}
            </Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  )
}
