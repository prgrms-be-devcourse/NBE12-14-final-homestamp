import { useEffect, useState } from "react"
import { Loader2 } from "lucide-react"
import { errorMessage } from "@/api/errors"
import type { SharingRoom } from "@/api/auth"
import { Button } from "@/components/ui/button"
import { StatusTag } from "@/components/common/home-dashboard"
import {
  SHARING_EMPTY_MESSAGE,
  SHARING_LOAD_FAILED,
  sharingHistoryLines,
  sharingRoomTitle,
  sharingStatusLine,
} from "@/features/member/sharing-text"

type State =
  | { state: "loading" }
  | { state: "ready"; rooms: SharingRoom[] }
  | { state: "failed"; message: string }

// 내 계정 창의 공유 내역 칸(06 S-18 "공유 내역", 4-2 GET /api/me/sharing, CONS-2·3, #747).
// 호실마다 지금 공유 상태와 내가 남긴 동의·그만두기·다시 공유 이력을 보여 줘요. 읽기 전용이라
// [공유 그만두기]·[다시 공유하기] 버튼과 결과 알림은 공유 중단 입구를 켤 때(#314) 더해요
export function SharingSection({
  load,
}: {
  load: () => Promise<SharingRoom[]>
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
              </li>
            ))}
          </ul>
        ))}
    </section>
  )
}
