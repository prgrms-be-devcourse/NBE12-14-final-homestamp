import { useEffect, useState } from "react"
import { Loader2 } from "lucide-react"
import { ApiError, errorMessage } from "@/api/errors"
import type { WithdrawPreview } from "@/api/auth"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import {
  DOWNLOAD_NOTE,
  NO_ROOM_IMPACT_MESSAGE,
  PREVIEW_UNAVAILABLE_MESSAGE,
  SHARED_KEEP_NOTE,
  SOLO_PURGE_NOTE,
  WITHDRAW_CONFIRM_MESSAGE,
  WITHDRAW_NOT_READY_MESSAGE,
  WITHDRAW_PASSWORD_MISMATCH,
  WITHDRAW_PASSWORD_REQUIRED,
  withdrawPreviewLines,
} from "@/features/member/withdraw-text"

type Preview =
  | { state: "loading" }
  | { state: "ready"; value: WithdrawPreview }
  | { state: "failed"; message: string }
  | { state: "unavailable" }

// 내 계정 창의 탈퇴 칸(06 S-18, KEEP-4c·4e). 영향받는 호실·진행 중인 수리 건을 보여 주고,
// 내려받기는 내 호실 목록의 호실별 내려받기(S-19)로 보내요. 비밀번호를 다시 넣고 한 번 더 확인한 뒤 탈퇴해요.
export function WithdrawSection({
  loadPreview,
  onWithdraw,
  onOpenRooms,
  disabled,
}: {
  // 없으면 안내를 불러올 수 없다고 보여요(서버 창구 #461 머지 전 HTTP 모드)
  loadPreview?: () => Promise<WithdrawPreview>
  // 없으면 [탈퇴하기]를 막아 둬요(#432 머지 전). 성공하면 부르는 쪽이 세션을 끝내고 로그인 전 화면으로 보내요
  onWithdraw?: (password: string) => Promise<void>
  onOpenRooms: () => void
  // 창의 다른 칸이 보내는 중일 때
  disabled?: boolean
}) {
  const [preview, setPreview] = useState<Preview>(
    loadPreview ? { state: "loading" } : { state: "unavailable" },
  )
  const [attempt, setAttempt] = useState(0)
  const [password, setPassword] = useState("")
  const [fieldError, setFieldError] = useState("")
  const [error, setError] = useState("")
  const [confirming, setConfirming] = useState(false)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    if (!loadPreview) return
    let alive = true
    loadPreview().then(
      (value) => alive && setPreview({ state: "ready", value }),
      (e) => alive && setPreview({ state: "failed", message: errorMessage(e) }),
    )
    return () => {
      alive = false
    }
  }, [loadPreview, attempt])

  const retry = () => {
    setPreview({ state: "loading" })
    setAttempt((n) => n + 1)
  }
  const askConfirm = () => {
    setError("")
    if (!password) {
      setFieldError(WITHDRAW_PASSWORD_REQUIRED)
      return
    }
    setFieldError("")
    setConfirming(true)
  }
  const withdraw = async () => {
    if (!onWithdraw) return
    setBusy(true)
    setError("")
    try {
      await onWithdraw(password)
    } catch (e) {
      setConfirming(false)
      // 비밀번호가 틀렸으면 칸 오류로 알리고 그 칸만 비워 다시 넣게 해요(KEEP-4c)
      if (e instanceof ApiError && e.code === "PASSWORD_MISMATCH") {
        setPassword("")
        setFieldError(WITHDRAW_PASSWORD_MISMATCH)
      } else setError(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  const lines =
    preview.state === "ready" ? withdrawPreviewLines(preview.value) : []
  const ready = onWithdraw !== undefined
  return (
    <section aria-labelledby="account-withdraw" className="space-y-2">
      <h3 id="account-withdraw" className="font-medium">
        탈퇴
      </h3>
      {preview.state === "loading" && (
        <p className="muted" role="status">
          <Loader2 className="inline animate-spin" /> 탈퇴하면 바뀌는 것을
          불러오고 있어요
        </p>
      )}
      {preview.state === "unavailable" && (
        <p className="muted">{PREVIEW_UNAVAILABLE_MESSAGE}</p>
      )}
      {preview.state === "failed" && (
        <div className="space-y-2">
          <p role="alert" className="text-sm text-destructive">
            탈퇴 전 안내를 불러오지 못했어요. {preview.message}
          </p>
          <Button type="button" variant="outline" size="sm" onClick={retry}>
            다시 불러오기
          </Button>
        </div>
      )}
      {preview.state === "ready" &&
        (lines.length > 0 ? (
          <ul
            aria-label="탈퇴하면 바뀌는 것"
            className="list-disc pl-5 text-sm"
          >
            {lines.map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
        ) : (
          <p className="text-sm">{NO_ROOM_IMPACT_MESSAGE}</p>
        ))}
      <p className="text-sm">{SOLO_PURGE_NOTE}</p>
      <p className="text-sm">{SHARED_KEEP_NOTE}</p>
      <small className="muted">{DOWNLOAD_NOTE}</small>
      <Button
        type="button"
        variant="outline"
        className="w-full"
        disabled={busy}
        onClick={onOpenRooms}
      >
        내려받기
      </Button>
      <div className="field">
        <label htmlFor="account-withdraw-password">비밀번호 다시 입력</label>
        <Input
          id="account-withdraw-password"
          type="password"
          autoComplete="current-password"
          value={password}
          disabled={!ready || busy}
          aria-invalid={fieldError ? true : undefined}
          aria-describedby={
            fieldError ? "account-withdraw-password-error" : undefined
          }
          onChange={(e) => {
            setPassword(e.target.value)
            setFieldError("")
            setConfirming(false)
          }}
        />
        {fieldError && (
          <small
            id="account-withdraw-password-error"
            role="alert"
            className="text-destructive"
          >
            {fieldError}
          </small>
        )}
      </div>
      {error && (
        <p role="alert" className="text-sm text-destructive">
          {error}
        </p>
      )}
      {!ready && (
        <small id="account-withdraw-not-ready" className="muted">
          {WITHDRAW_NOT_READY_MESSAGE}
        </small>
      )}
      {confirming ? (
        <div className="space-y-2">
          <p className="text-sm font-medium">{WITHDRAW_CONFIRM_MESSAGE}</p>
          <div className="flex gap-2">
            <Button
              type="button"
              variant="outline"
              disabled={busy}
              onClick={() => setConfirming(false)}
            >
              취소
            </Button>
            <Button
              type="button"
              variant="destructive"
              className="flex-1"
              disabled={busy}
              onClick={() => void withdraw()}
            >
              {busy && <Loader2 className="animate-spin" />}
              탈퇴하기
            </Button>
          </div>
        </div>
      ) : (
        <Button
          type="button"
          variant="destructive"
          className="w-full"
          disabled={!ready || busy || disabled}
          aria-describedby={ready ? undefined : "account-withdraw-not-ready"}
          onClick={askConfirm}
        >
          탈퇴하기
        </Button>
      )}
    </section>
  )
}
