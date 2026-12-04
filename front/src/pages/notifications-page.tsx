import { useEffect, useState } from "react"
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
import type { SharingRoom } from "@/api/auth"
import { SharingButtons } from "@/features/room/sharing-card"
import type { SharingRoomActions } from "@/features/member/sharing-section"
import { resumableRooms } from "@/lib/resumable-rooms"

// 알림 목록(S-04, GET /api/me/notifications). 읽음은 응답·동의가 아니에요.
export function NotificationsPage({
  accountId,
  rooms,
  version,
  visible = () => true,
  onRead = () => {},
  onOpen,
  recordName = () => undefined,
  resume,
}: {
  accountId: string
  rooms: Room[]
  version: unknown
  // 홈·배지와 같은 기준으로 보일 알림만(접근할 수 없는 호실의 알림은 빼요)
  visible?: (n: Notice) => boolean
  // 읽음을 보낸 뒤(성공·실패 모두) 앱 상태를 맞춰요
  onRead?: () => void
  onOpen: (n: Notice) => void
  // 줄에 붙일 기록 이름(같은 호실의 다른 수리 건을 구분). 화면이 이미 받아 둔 기록에서만 찾고, 못 찾으면 이름 없이 호실만
  recordName?: (n: Notice) => string | undefined
  // 자동 마감 예고의 [다시 공유하기]. 없으면 그리지 않아요
  resume?: {
    load: () => Promise<SharingRoom[]>
    actions: SharingRoomActions
  }
}) {
  const api = useApi()
  const q = useApiQuery(
    (a) => a.listNotifications({ accountId }),
    [accountId, version],
  )
  const [busy, setBusy] = useState(false)
  // 다시 공유할 수 있는 호실(자동 마감 예고가 있을 때만, 모든 호실을 공유 내역 한 번으로 받아요). 처음 받는 중·실패면 버튼을 그리지 않아요
  const [resumable, setResumable] = useState<
    ReadonlyMap<string, SharingRoom["mySide"]>
  >(new Map())
  const [resumeTick, setResumeTick] = useState(0)
  const autocloseRooms = (q.data || [])
    .filter((n) => n.topic === "AUTOCLOSE_SOON" && n.roomId)
    .map((n) => n.roomId)
    .join(",")
  const loadSharing = resume?.load
  useEffect(() => {
    if (!loadSharing || !autocloseRooms) return
    let alive = true
    loadSharing().then(
      (rooms) => alive && setResumable(resumableRooms(rooms)),
      // 받지 못하면 앞 판단을 그대로 둬요. 처음이면 비어 있어 버튼이 없고, 저장 뒤 다시 받기라면 열린 창(실패 안내)이 닫히지 않아요.
      // 이미 다시 공유한 뒤 다시 누르면 서버가 거절해 상태가 두 번 바뀌지 않아요(CONS-3c)
      () => {},
    )
    return () => {
      alive = false
    }
  }, [loadSharing, autocloseRooms, resumeTick])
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
  const firstAutoclose = new Map<string, string>()
  for (const n of list)
    if (n.topic === "AUTOCLOSE_SOON" && !firstAutoclose.has(n.roomId))
      firstAutoclose.set(n.roomId, n.id)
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
                  ? [rooms.find((r) => r.id === n.roomId)?.name, recordName(n)]
                      .filter(Boolean)
                      .join(" · ")
                  : "내 계정"}
              </small>
              {resume &&
                n.topic === "AUTOCLOSE_SOON" &&
                resumable.has(n.roomId) &&
                // 같은 호실의 예고가 30일·7일 전 두 줄이어도 버튼은 위(먼저 보이는) 한 줄에만
                firstAutoclose.get(n.roomId) === n.id && (
                  <SharingButtons
                    canStop={false}
                    canResume
                    counterpartName={
                      resumable.get(n.roomId) === "TENANT" ? "집주인" : "세입자"
                    }
                    loadPreview={
                      resume.actions.loadPreview
                        ? () => resume.actions.loadPreview!(n.roomId)
                        : undefined
                    }
                    // 성공·실패 모두 지금 서버 판단을 다시 받아요(이미 다시 공유했으면 버튼이 사라져요)
                    onResume={(seen) =>
                      resume.actions
                        .resume(n.roomId, seen)
                        .finally(() => setResumeTick((t) => t + 1))
                    }
                    onStop={() => Promise.resolve(false)}
                  />
                )}
            </div>
            <Button
              size="sm"
              variant="outline"
              aria-label={`${n.title} ${openLabel(n)}`}
              onClick={() => openNotice(n)}
            >
              {openLabel(n)}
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

// 알림 줄 버튼 문구. 거주 종료 안내는 퇴거·정산 화면으로 가서 [정산 보기](08 부록 "거주 종료 안내", #821),
// 그 밖의 호실 알림은 [기록 보기], 계정 알림은 [보기]예요. 갈 곳은 noticeDestination이 정해요
function openLabel(n: Pick<Notice, "roomId" | "topic">) {
  if (!n.roomId) return "보기"
  return n.topic === "RESIDENCE_ENDED" ? "정산 보기" : "기록 보기"
}
