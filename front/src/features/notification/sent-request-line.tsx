import { useRef, useState } from "react"
import { Loader2 } from "lucide-react"
import { Button } from "@/components/ui/button"
import { ApiError, errorMessage } from "@/api/errors"
import type { Session } from "@/api/types"
import {
  lineText,
  RESEND_USED_TEXT,
  SENT_NOTE,
  type SentRequest,
  type SentRequestsApi,
} from "@/api/sent-requests"
import { timeLeft } from "@/lib/room-end"

// 보낸 쪽 통지 상태 한 줄과 [다시 보내기](03 K "보낸 사람에게", 06 NOTI-4·NOTI-6b, #536).
// 어느 화면의 어느 카드에 둘지는 화면 주인이 정해요(07 WBS 2장: 화면 C, API D). 이 컴포넌트는 서버 값만 그려요:
// - 한 줄은 서버의 line, 버튼은 resend가 있을 때만(횟수·실패 원인·자격을 다시 계산하지 않음, #673)
// - 남은 시간은 받았어요·열어 봤어요에서 기한이 있을 때만. 보냈어요는 "받으면 그때부터 72시간을 세요"
// - 다시 보낸 뒤에는 onChanged로 목록을 다시 받아요(다시 보낸 직후 줄은 서버가 "곧 보낼게요"로 줌)
export function SentRequestLine({
  item,
  session,
  api,
  onChanged,
  now = new Date(),
}: {
  item: SentRequest
  session: Session
  api: SentRequestsApi
  onChanged: () => void
  now?: Date
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string>()
  // 같은 누름의 다시 시도(연결 오류 뒤)는 같은 키로 보내 두 번 보내지 않아요. 성공하면 비워요
  const key = useRef<string | undefined>(undefined)
  const text = lineText(item)
  if (!text) return null
  const counting =
    (item.line === "DELIVERED" || item.line === "VIEWED") && item.remainingUntil
      ? timeLeft(item.remainingUntil, now)
      : null

  const resend = async () => {
    if (!item.resend || busy) return
    key.current ??= crypto.randomUUID()
    setBusy(true)
    setError(undefined)
    try {
      await api.resend(session, item.resend, key.current)
      key.current = undefined
      onChanged()
    } catch (e) {
      if (e instanceof ApiError && e.code === "RESEND_USED") {
        key.current = undefined
        setError(RESEND_USED_TEXT)
        onChanged()
      } else if (e instanceof ApiError && e.status >= 400 && e.status < 500) {
        key.current = undefined
        setError(errorMessage(e))
        onChanged()
      } else {
        setError(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="grid gap-1 text-sm" data-testid="sent-request-line">
      <span>
        {text}
        {item.line === "SENT" && (
          <span className="muted">{` · ${SENT_NOTE}`}</span>
        )}
        {counting && <span className="muted">{` · ${counting}`}</span>}
      </span>
      {item.resend && (
        <Button
          type="button"
          size="sm"
          variant="outline"
          disabled={busy}
          onClick={() => void resend()}
        >
          {busy && <Loader2 className="animate-spin" />}이 번호가 맞아요, 다시
          보내기
        </Button>
      )}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
    </div>
  )
}
