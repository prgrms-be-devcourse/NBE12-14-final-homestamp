import { useState } from "react"
import { Bell, CheckCheck, ChevronRight } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Panel } from "@/components/common/blocks"
import {
  EmptyState,
  ErrorState,
  LoadingState,
} from "@/components/common/states"
import { useApi, useApiQuery } from "@/api/hooks"
import { errorMessage } from "@/api/errors"
import type { Notice, Room } from "@/data/demo"

// 알림 목록(S-04, GET /api/me/notifications). 읽음은 응답·동의가 아니에요.
export function NotificationsPage({
  accountId,
  rooms,
  version,
  visible = () => true,
  onRead = () => {},
  onOpen,
}: {
  accountId: string
  rooms: Room[]
  version: unknown
  // 홈·배지와 같은 기준으로 보일 알림만(접근할 수 없는 호실의 알림은 빼요)
  visible?: (n: Notice) => boolean
  // 읽음을 보낸 뒤(성공·실패 모두) 앱 상태를 맞춰요
  onRead?: () => void
  onOpen: (n: Notice) => void
}) {
  const api = useApi()
  const q = useApiQuery(
    (a) => a.listNotifications({ accountId }),
    [accountId, version],
  )
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  async function readAll() {
    setBusy(true)
    setError("")
    try {
      await api.readAllNotifications({ accountId })
    } catch (e) {
      setError(errorMessage(e))
    } finally {
      setBusy(false)
      q.reload()
      onRead()
    }
  }
  async function openNotice(n: Notice) {
    try {
      await api.readNotification({ accountId }, n.id)
      onRead()
    } catch {
      /* 읽음 표시가 실패해도 기록은 열어요 */
    }
    onOpen(n)
  }
  const list = (q.data || []).filter(visible)
  // 응답 필요 알림은 "모두 읽음"이 읽지 않아요(열어 볼 때만 읽음, #507)
  const readable = list.some((n) => !n.read && n.kind !== "RESPONSE")
  return (
    <Panel
      title="알림 목록"
      action={
        list.length > 0 ? (
          <Button
            size="sm"
            variant="outline"
            disabled={busy || !readable}
            onClick={readAll}
          >
            <CheckCheck size={15} aria-hidden />
            모두 읽음
          </Button>
        ) : undefined
      }
    >
      {list.length > 0 && (
        <p className="muted mb-4 text-sm">
          읽음 처리는 응답이나 동의가 아니에요.
        </p>
      )}
      {q.loading && !q.data ? (
        <LoadingState label="알림을 불러오는 중이에요" />
      ) : q.error ? (
        <ErrorState message={q.error} onRetry={q.reload} />
      ) : !list.length ? (
        <EmptyState
          title="새로운 알림이 없어요."
          description="답해야 할 일이 생기면 여기에 모여요."
        />
      ) : (
        list.map((n) => (
          <div className={`notice-row ${n.read ? "read" : ""}`} key={n.id}>
            <Bell size={20} aria-hidden />
            <div>
              <strong className="flex items-center gap-2">
                {!n.read && (
                  <span
                    className="size-2 shrink-0 rounded-full bg-turn"
                    aria-label="새 알림"
                  />
                )}
                <span>{n.title}</span>
              </strong>
              <small>
                {n.roomId
                  ? rooms.find((r) => r.id === n.roomId)?.name
                  : "내 계정"}
              </small>
            </div>
            <Button
              size="sm"
              variant="outline"
              aria-label={`${n.title} ${n.roomId ? "기록 보기" : "보기"}`}
              onClick={() => openNotice(n)}
            >
              {n.roomId ? "기록 보기" : "보기"}
              <ChevronRight size={15} aria-hidden />
            </Button>
          </div>
        ))
      )}
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
    </Panel>
  )
}
