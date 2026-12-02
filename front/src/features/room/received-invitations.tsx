import { useState } from "react"
import { ChevronRight } from "lucide-react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Panel, Status } from "@/components/common/blocks"
import { inviteeSide, isSettlementInvitation } from "@/lib/workflows"
import { maskPhone } from "@/lib/phone"
import type { Room } from "@/data/demo"
import { sideText } from "@/lib/words"

// 받은 초대: 가입할 때 인증한 번호와 호실의 초대 번호가 같은 초대만 받아 보여 줍니다(거르는 일은 화면 위쪽에서).
// 정산 초대 링크는 내용 없이 '퇴거 정산 확인 요청이 있어요'만 보여 줍니다(호실 별칭·금액 없음).
export function ReceivedInvitations({
  rooms,
  accountPhone,
  onOpen,
  className = "mb-5",
  compact = false,
}: {
  rooms: Room[]
  accountPhone: string
  onOpen: (room: Room) => void
  className?: string
  compact?: boolean
}) {
  const [listOpen, setListOpen] = useState(false)
  if (!rooms.length) return null

  const renderItem = (room: Room, handleOpen: (r: Room) => void) =>
    isSettlementInvitation(room) ? (
      <div className="received-invitation" key={room.id}>
        <div>
          <h3>퇴거 정산 확인 요청이 있어요</h3>
          <Status>정산 초대 링크</Status>
          <p className="muted">금액과 항목은 연결 후 볼 수 있어요.</p>
        </div>
        <Button size="sm" variant="outline" onClick={() => handleOpen(room)}>
          초대 확인하기
          <ChevronRight />
        </Button>
      </div>
    ) : (
      <div className="received-invitation" key={room.id}>
        <div>
          <h3>{room.name}</h3>
          {/* 서버 초대(06 4-3 invitations)는 호실 별칭 대신 주소(시·구·동)와 가린 이름만 줘요. 초대 날짜는 주지 않아요 */}
          {room.invitation && <p>{room.address}</p>}
          <p>
            보낸 사람: {sideText(room.creator)} · 내 자리:{" "}
            {sideText(inviteeSide(room))}
          </p>
          <Status>{room.connection}</Status>
          {!room.invitation && (
            <p className="muted">
              초대 날짜:{" "}
              {room.invitedAt ? (
                <time dateTime={room.invitedAt}>
                  {new Date(room.invitedAt).toLocaleString("ko-KR", {
                    timeZone: "Asia/Seoul",
                  })}
                </time>
              ) : (
                "날짜 정보 없음"
              )}
            </p>
          )}
        </div>
        <Button size="sm" variant="outline" onClick={() => handleOpen(room)}>
          초대 확인하기
          <ChevronRight />
        </Button>
      </div>
    )

  if (compact) {
    const first = rooms[0]
    const firstTitle = isSettlementInvitation(first)
      ? "퇴거 정산 확인 요청"
      : first.invitation && first.address
        ? `${first.name} (${first.address})`
        : first.name
    const summary =
      rooms.length === 1 ? firstTitle : `${firstTitle} 외 ${rooms.length - 1}건`
    return (
      <>
        <section
          aria-labelledby="home-invitations"
          className={`flex min-w-0 flex-wrap items-center justify-between gap-3 rounded-[14px] bg-white px-4 py-3 shadow-[inset_0_0_0_1.5px_var(--color-brand)] ${className}`}
        >
          <div className="flex min-w-0 flex-1 items-center gap-2.5">
            <span className="inline-grid h-7 min-w-7 shrink-0 place-items-center rounded-full bg-brand px-1.5 text-sm font-extrabold text-white tabular-nums">
              {rooms.length}
            </span>
            <div className="flex min-w-0 flex-1 flex-wrap items-baseline gap-x-2 gap-y-0.5">
              <h2
                id="home-invitations"
                className="m-0 shrink-0 text-[15px] font-extrabold text-ink"
              >
                받은 연결 요청
              </h2>
              <span className="truncate text-sm text-sub">{summary}</span>
            </div>
          </div>
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="min-w-[124px] shrink-0 justify-center"
            onClick={() =>
              rooms.length === 1 ? onOpen(first) : setListOpen(true)
            }
          >
            {rooms.length === 1 ? "초대 확인하기" : "요청 보기"}
            <ChevronRight />
          </Button>
        </section>
        {rooms.length > 1 && (
          <Dialog open={listOpen} onOpenChange={setListOpen}>
            <DialogContent className="app-dialog">
              <DialogHeader>
                <DialogTitle>
                  받은 초대 · 연결 요청 ({rooms.length}건)
                </DialogTitle>
                <DialogDescription>
                  인증 번호({maskPhone(accountPhone)})로 받은 초대예요. 수락하면
                  함께 볼 수 있어요.
                </DialogDescription>
              </DialogHeader>
              <div className="flex flex-col gap-2">
                {rooms.map((room) =>
                  renderItem(room, (r) => {
                    setListOpen(false)
                    onOpen(r)
                  }),
                )}
              </div>
            </DialogContent>
          </Dialog>
        )}
      </>
    )
  }

  return (
    <Panel className={className} title="받은 초대 · 연결 요청">
      <p className="muted text-sm">
        인증 번호({maskPhone(accountPhone)})로 받은 초대예요. 수락하면 함께 볼
        수 있어요.
      </p>
      {rooms.map((room) => renderItem(room, onOpen))}
    </Panel>
  )
}
