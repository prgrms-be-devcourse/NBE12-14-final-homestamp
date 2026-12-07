import { useContext, useMemo, useRef, useState, type ReactNode } from "react"
import { ChevronDown, ChevronRight } from "lucide-react"
import { Button } from "@/components/ui/button"
import { useApiQuery } from "@/api/hooks"
import { ApiError, errorMessage } from "@/api/errors"
import { SentRequestsContext } from "./sent-requests-context"
import {
  failedGuide,
  historyRows,
  lineText,
  remainingText,
  RESEND_BLOCKED,
  sentFor,
} from "@/lib/sent-requests"
import { recordTimeText } from "@/lib/repair-rules"
import { cn } from "cn"

// 내가 보낸 요청 목록을 읽어 아래 줄들에 나눠 줘요(06 4-9 GET /api/rooms/{id}/sent-requests).
// refreshKey가 바뀔 때(수리 건을 다시 읽었을 때) 같이 다시 읽어요. 읽기에 실패하면 줄만 빠지고 화면은 그대로예요
export function SentRequestsProvider({
  roomId,
  enabled,
  refreshKey,
  children,
}: {
  roomId: string
  // 로그인한 회원이 보는 화면일 때만(링크로 보는 사람에게는 통지 상태가 없음)
  enabled: boolean
  refreshKey?: unknown
  children: ReactNode
}) {
  const { data, reload } = useApiQuery(
    async (api) =>
      enabled && api.sentRequests
        ? { api: api.sentRequests, list: await api.sentRequests.list(roomId) }
        : null,
    [roomId, enabled, refreshKey],
  )
  const value = useMemo(
    () => (data ? { api: data.api, list: data.list, reload } : null),
    [data, reload],
  )
  return (
    <SentRequestsContext.Provider value={value}>
      {children}
    </SentRequestsContext.Provider>
  )
}

// 보낸 쪽 통지 상태 한 줄(06 NOTI-4a·4b·6b, 03 K "보낸 사람에게"). 내가 보낸 요청이 기다림·미확인이고 통지가 있을 때만 보여요.
// 줄을 누르면 알림 이력을 시각과 함께 펼쳐요. [다시 보내기]는 서버가 resend를 줄 때만 보여요(횟수·원인은 서버가 정함)
export function SentLine({
  kind,
  target,
  className,
}: {
  // 응답 요청 종류(DEFECT_CONFIRM·CLOSE_CONFIRM·AMOUNT_CONFIRM …)
  kind: string
  // 요청이 가리키는 기록
  target: { kind: string; id: string }
  className?: string
}) {
  const ctx = useContext(SentRequestsContext)
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState("")
  // 다시 보내기를 시작했거나 막힌 통지. 목록을 다시 읽어 서버 값이 바뀌기 전까지 버튼을 숨기고 "곧 보낼게요"로 둬요
  const [started, setStarted] = useState<string>()
  const [blocked, setBlocked] = useState<string>()
  // 같은 누름을 다시 보낼 때(연결 끊김) 같은 멱등 키를 써요. 서버가 답하면 비워요
  const keyRef = useRef<{ noticeId: string; key: string }>(undefined)
  const s = ctx ? sentFor(ctx.list, kind, target) : undefined
  if (!ctx || !s) return null
  const pending = s.resend !== null && s.resend === started
  const shown = pending
    ? { line: "SOON" as const, renotified: false }
    : { line: s.line, renotified: s.renotified }
  const left = pending ? undefined : remainingText(s)
  const canResend =
    s.resend !== null && !pending && s.resend !== blocked && !busy
  const rows = historyRows(s.history)
  const guide = pending ? [] : failedGuide(s)
  const resend = async (noticeId: string) => {
    if (keyRef.current?.noticeId !== noticeId)
      keyRef.current = { noticeId, key: crypto.randomUUID() }
    setBusy(true)
    setMessage("")
    try {
      await ctx.api.resend(noticeId, keyRef.current.key)
      keyRef.current = undefined
      setStarted(noticeId)
      ctx.reload()
    } catch (e) {
      const code = e instanceof ApiError ? e.code : undefined
      const known = code ? RESEND_BLOCKED[code] : undefined
      if (known) {
        keyRef.current = undefined
        setBlocked(noticeId)
        setMessage(known)
        ctx.reload()
      } else {
        setMessage(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className={cn("flex flex-col gap-1.5 text-[13px]", className)}>
      <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
        <button
          type="button"
          className="inline-flex min-h-7 items-center gap-1 rounded-md text-left text-sub hover:text-ink focus-visible:outline-2 focus-visible:outline-brand"
          aria-expanded={open}
          onClick={() => setOpen((v) => !v)}
        >
          {open ? (
            <ChevronDown size={14} aria-hidden />
          ) : (
            <ChevronRight size={14} aria-hidden />
          )}
          <span>
            <span className="sr-only">알림 이력 · </span>
            {lineText(shown)}
            {left ? ` · ${left}` : ""}
          </span>
        </button>
        {canResend && (
          <Button
            variant="outline"
            size="sm"
            onClick={() => s.resend && resend(s.resend)}
          >
            다시 보내기
          </Button>
        )}
        {/* 보내는 중인 줄은 작업자가 보낸 뒤에도 화면을 다시 읽기 전까지 그대로예요. 새 폴링 없이 기존 다시 읽기만 불러요(UX-14) */}
        {(shown.line === "SOON" || shown.line === "SENT") && (
          <button
            type="button"
            className="min-h-7 rounded-md text-brand underline-offset-2 hover:underline focus-visible:outline-2 focus-visible:outline-brand"
            onClick={() => ctx.reload()}
          >
            상태 새로 보기
          </button>
        )}
      </div>
      {guide.length > 0 && (
        <div className="flex flex-col gap-0.5 text-sub">
          {guide.map((g) => (
            <p key={g}>{g}</p>
          ))}
        </div>
      )}
      {message && (
        <p role="status" className="text-sub">
          {message}
        </p>
      )}
      {open && (
        <ol
          aria-label="알림 이력"
          className="m-0 flex list-none flex-col gap-1 rounded-[10px] bg-soft px-3 py-2 text-sub"
        >
          {rows.length ? (
            rows.map((row, i) => (
              <li key={i} className="flex flex-col gap-0.5">
                <strong className="font-bold text-ink">{row.title}</strong>
                <span className="[overflow-wrap:anywhere]">
                  {row.times
                    .map((t) => `${t.label} ${recordTimeText(t.at)}`)
                    .join(" · ")}
                </span>
              </li>
            ))
          ) : (
            <li>아직 남은 이력이 없어요.</li>
          )}
        </ol>
      )}
    </div>
  )
}
