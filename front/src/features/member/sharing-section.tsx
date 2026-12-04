import { useEffect, useState } from "react"
import { Loader2 } from "lucide-react"
import { errorMessage } from "@/api/errors"
import type { SharingRoom } from "@/api/auth"
import type { ResumeSharingPreview } from "@/api/sharing"
import { Button } from "@/components/ui/button"
import { StatusTag } from "@/components/common/home-dashboard"
import { SharingButtons } from "@/features/room/sharing-card"
import {
  SHARING_EMPTY_MESSAGE,
  SHARING_LOAD_FAILED,
  sharingHistoryLines,
  sharingRoomTitle,
  sharingStatusLine,
} from "@/features/member/sharing-text"

const has = (room: SharingRoom, action: string) =>
  room.availableActions?.includes(action) ?? false

type State =
  | { state: "loading" }
  | { state: "ready"; rooms: SharingRoom[] }
  | { state: "failed"; message: string }

// 호실마다 [공유 그만두기]·[다시 공유하기]를 누를 때 쓰는 것. 없으면(목업 등) 버튼을 그리지 않아요
export interface SharingRoomActions {
  loadPreview?: (roomId: string) => Promise<ResumeSharingPreview>
  stop: (roomId: string) => Promise<boolean>
  resume: (roomId: string, seenRecordCount: number) => Promise<boolean>
  // 바뀐 문구로 다시 동의(CONS-2c). 없으면 버튼을 그리지 않아요
  reconsent?: (roomId: string) => Promise<boolean>
}

// 내 계정 창의 공유 내역 칸(06 S-18 "공유 내역", 4-2 GET /api/me/sharing, CONS-2·3, #747).
// 호실마다 지금 공유 상태와 내가 남긴 동의·그만두기·다시 공유 이력을 보여 줘요.
// [공유 그만두기]·[다시 공유하기]는 서버가 준 availableActions로만 그리고(호실 상세와 같은 판단, #314),
// 저장에 성공하면 목록을 다시 받아요. 그만둔 결과는 서버가 알림함에 남겨요(SHARING_STOPPED, #314)
export function SharingSection({
  load,
  actions,
}: {
  load: () => Promise<SharingRoom[]>
  actions?: SharingRoomActions
}) {
  const [data, setData] = useState<State>({ state: "loading" })
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    let alive = true
    load().then(
      (rooms) => alive && setData({ state: "ready", rooms }),
      (e) => alive && setData({ state: "failed", message: errorMessage(e) }),
    )
    return () => {
      alive = false
    }
  }, [load, attempt])

  const retry = () => {
    setData({ state: "loading" })
    setAttempt((n) => n + 1)
  }
  // 저장에 성공하면 지금 목록을 둔 채 다시 받아 새 상태·이력·버튼으로 그려요
  const reloaded = (ok: boolean) => {
    if (ok) setAttempt((n) => n + 1)
    return ok
  }

  return (
    <section aria-labelledby="account-sharing" className="space-y-2">
      <h3 id="account-sharing" className="font-medium">
        공유 내역
      </h3>
      {data.state === "loading" && (
        <p className="muted" role="status">
          <Loader2 className="inline animate-spin" /> 공유 내역을 불러오고
          있어요
        </p>
      )}
      {data.state === "failed" && (
        <div className="space-y-2">
          <p role="alert" className="text-sm text-destructive">
            {SHARING_LOAD_FAILED} {data.message}
          </p>
          <Button type="button" variant="outline" size="sm" onClick={retry}>
            다시 불러오기
          </Button>
        </div>
      )}
      {data.state === "ready" &&
        (data.rooms.length === 0 ? (
          <p className="text-sm">{SHARING_EMPTY_MESSAGE}</p>
        ) : (
          <ul aria-label="호실별 공유 내역" className="space-y-3">
            {data.rooms.map((room) => (
              <li key={room.roomId} className="space-y-1 text-sm">
                <div className="flex flex-wrap items-center gap-2">
                  <p className="font-medium">{sharingRoomTitle(room)}</p>
                  <StatusTag
                    raw
                    tone={
                      room.joinedAway || room.myStatus === "SHARING_STOPPED"
                        ? "progress"
                        : room.counterpartStatus === "CONNECTED"
                          ? "done"
                          : room.counterpartStatus === "INVITED"
                            ? "wait"
                            : "progress"
                    }
                  >
                    {sharingStatusLine(room)}
                  </StatusTag>
                </div>
                <ol
                  aria-label={`${sharingRoomTitle(room)} 이력`}
                  className="list-disc pl-5"
                >
                  {sharingHistoryLines(room.history).map((line) => (
                    <li key={line.key}>
                      {line.text} · {line.at}
                    </li>
                  ))}
                </ol>
                {actions && (
                  <SharingButtons
                    inlineDialog
                    canStop={has(room, "stop-sharing")}
                    canResume={has(room, "resume-sharing")}
                    canReconsent={has(room, "reconsent-sharing")}
                    onReconsent={
                      actions.reconsent
                        ? () => actions.reconsent!(room.roomId).then(reloaded)
                        : undefined
                    }
                    counterpartName={
                      room.mySide === "TENANT" ? "집주인" : "세입자"
                    }
                    loadPreview={
                      actions.loadPreview
                        ? () => actions.loadPreview!(room.roomId)
                        : undefined
                    }
                    onStop={() => actions.stop(room.roomId).then(reloaded)}
                    onResume={(seen) =>
                      actions.resume(room.roomId, seen).then(reloaded)
                    }
                  />
                )}
              </li>
            ))}
          </ul>
        ))}
    </section>
  )
}
