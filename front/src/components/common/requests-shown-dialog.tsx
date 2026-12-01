import { useEffect, useRef } from "react"
import { ArrowRight } from "lucide-react"
import type { AnswerCard } from "@/api/answers"
import { useApi } from "@/api/hooks"
import {
  markShownInChunks,
  shownRequestIds,
  useRoomAnswers,
} from "@/api/requests-shown"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"

// 연결·다시 공유를 마친 화면의 "확인할 것 N건 · [확인 카드 열기]"(06 LINK-1e·CONS-3k, decisions 2026-11-18, #471·#751).
// 이 목록을 실제로 그린 것이 그 요청들의 첫 통지(알림 열람)라, 그린 뒤 requests/shown을 한 번 불러요(06 4-1).

// 목록 본문. 카드가 없으면 그리지 않고 shown도 부르지 않아요. 그린 뒤 한 번만 불러요(다시 그려도 한 번)
export function RequestsShownList({
  accountId,
  roomId,
  cards,
  onOpen,
}: {
  accountId: string
  roomId: string
  cards: readonly AnswerCard[]
  onOpen: () => void
}) {
  const api = useApi()
  const sent = useRef(false)
  const drawn = cards.length > 0
  useEffect(() => {
    if (!drawn || sent.current) return
    sent.current = true
    void markShownInChunks(api, accountId, roomId, shownRequestIds(cards))
  }, [drawn, api, accountId, roomId, cards])

  if (!drawn) return null
  return (
    <div className="grid gap-3">
      <p>
        하나씩 열어 확인해 주세요. 열어 보기만 해서는 답한 것으로 남지 않아요.
      </p>
      <ul className="grid gap-2">
        {cards.map((c) => (
          <li key={c.requestId}>
            <strong>{c.title}</strong>
            {c.detail && <span className="muted"> · {c.detail}</span>}
          </li>
        ))}
      </ul>
      <div className="modal-footer">
        <Button type="button" onClick={onOpen}>
          확인 카드 열기
          <ArrowRight />
        </Button>
      </div>
    </div>
  )
}

// 마친 화면 위에 띄우는 창. roomId를 주면 그 호실의 내가 답할 것을 읽어 1건 이상일 때만 열어요.
// 0건·읽기 실패면 열지 않고 onClose를 불러요. 연결(#751)에서 쓰고, 다시 공유는 CONS-3 입구 작업에서 같은 창을 써요.
// [확인 카드 열기]는 창을 닫아요: 연결·다시 공유 뒤에는 홈(확인 카드가 맨 위)에 있어요
export function RequestsShownDialog({
  accountId,
  roomId,
  description,
  onClose,
}: {
  accountId: string
  roomId: string | undefined
  description: string
  onClose: () => void
}) {
  const cards = useRoomAnswers(accountId, roomId)
  const empty = cards !== undefined && cards.length === 0
  useEffect(() => {
    if (roomId && empty) onClose()
  }, [roomId, empty, onClose])
  const open = Boolean(roomId && cards?.length)
  return (
    <Dialog
      open={open}
      onOpenChange={(v) => {
        if (!v) onClose()
      }}
    >
      <DialogContent className="app-dialog sm:max-w-lg">
        <DialogHeader>
          <DialogTitle>{`확인할 것 ${cards?.length ?? 0}건`}</DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        {open && roomId && cards && (
          <RequestsShownList
            accountId={accountId}
            roomId={roomId}
            cards={cards}
            onOpen={() => {
              onClose()
              window.scrollTo({ top: 0 })
            }}
          />
        )}
      </DialogContent>
    </Dialog>
  )
}
