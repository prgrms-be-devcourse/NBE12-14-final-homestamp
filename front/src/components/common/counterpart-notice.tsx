import { User } from "lucide-react"
import { Button } from "@/components/ui/button"
import { cn } from "cn"
import { other, type Role, type Room } from "@/data/demo"
import { sideName } from "@/lib/words"

// "확인 없음" 표시 중 호실 단위 안내(08-화면-기본-틀 8장, 09 5장 "같은 뜻은 한 부품").
// 상대가 아직 없으면 제목 옆에 작게 "혼자 기록하고 있어요"(줄마다 붙이지 않음).
// 초대했지만 연결 전이면 돈·정산 화면에 "아직 연결하지 않았어요 · 돈은 혼자 기록돼요".
export function CounterpartNotice({
  room,
  role,
  moneyPage,
  onInvite,
  className,
}: {
  room: Room
  role: Role
  // 돈·정산 화면이면 연결 전 안내도 보여요
  moneyPage: boolean
  // 호실의 availableActions에 invite가 있을 때만 버튼을 그려요
  onInvite?: () => void
  className?: string
}) {
  const them = sideName(other(role))
  const bar = cn(
    "inline-flex max-w-full flex-wrap items-center gap-x-2 gap-y-0.5 rounded-full border border-line bg-white px-2.5 py-1 text-xs font-medium text-sub shadow-[0_1px_2px_#1f2a3308]",
    className,
  )
  if (room.connection === "연결 전")
    return (
      <div role="note" className={bar}>
        <User size={13} className="shrink-0 text-hint" aria-hidden />
        <span>혼자 기록하고 있어요</span>
        {onInvite && (
          <Button
            variant="link"
            size="sm"
            className="h-auto min-h-0 p-0 text-xs font-bold text-brand"
            onClick={onInvite}
          >
            상대 초대하기
          </Button>
        )}
      </div>
    )
  if (room.connection === "초대됨" && moneyPage)
    return (
      <div role="note" className={bar}>
        <User size={13} className="shrink-0 text-hint" aria-hidden />
        <span>{them} 님이 아직 연결하지 않았어요 · 돈은 혼자 기록돼요</span>
        {onInvite && room.status === "거주 중" && (
          <Button
            variant="link"
            size="sm"
            className="h-auto min-h-0 p-0 text-xs font-bold text-brand"
            onClick={onInvite}
          >
            다시 초대하기
          </Button>
        )}
      </div>
    )
  return null
}
