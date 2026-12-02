import { User } from "lucide-react"
import { cn } from "cn"
import { other, type Role, type Room } from "@/data/demo"
import { sideName } from "@/lib/words"

// 호실 연결 상태 안내(08-화면-기본-틀 8장, 09 5장 "같은 뜻은 한 부품").
// 호실 머리말 아래에서 연결 상태와 초대·다시 초대 행동을 한 번 보여요(08 8장).
export function CounterpartNotice({
  room,
  role,
  moneyPage,
  onInvite,
  onReinvite,
  className,
}: {
  room: Room
  role: Role
  // 돈·정산 화면이면 연결 전 돈 기록 안내를 덧붙여요
  moneyPage: boolean
  // 호실의 availableActions에 invite가 있을 때(연결 전)
  onInvite?: () => void
  // 호실의 availableActions에 counterpart-phone이 있을 때(초대됨·거절됨)
  onReinvite?: () => void
  className?: string
}) {
  const them = sideName(other(role))
  const s = room.server
  const bar = cn(
    "inline-flex max-w-full flex-wrap items-center gap-x-2 gap-y-0.5 rounded-full border border-line bg-white px-2.5 py-1 text-xs leading-normal font-medium text-sub shadow-[0_1px_2px_#1f2a3308]",
    className,
  )
  const actionLink =
    "-my-1 inline-flex min-h-8 cursor-pointer items-center border-0 bg-transparent px-1.5 text-xs leading-normal font-bold text-brand underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand max-md:min-h-10"

  let message: string | undefined
  let actionLabel: string | undefined
  let onAction: (() => void) | undefined

  if (room.counterpartLeft || s?.counterpartStatus === "WITHDRAWN") {
    message = `${them} 님이 탈퇴했어요 · 혼자 기록하고 있어요`
  } else if (s?.myStatus === "SHARING_STOPPED") {
    message = "공유를 그만둔 호실이에요"
  } else if (s?.counterpartStatus === "SHARING_STOPPED") {
    message = `${them} 님이 공유를 그만뒀어요`
  } else if (room.connection === "연결 전") {
    message = "혼자 기록하고 있어요"
    if (onInvite) {
      actionLabel = "상대 초대하기"
      onAction = onInvite
    }
  } else if (room.connection === "초대됨") {
    message = moneyPage
      ? `${them} 님이 아직 연결하지 않았어요 · 돈은 혼자 기록돼요`
      : `${them} 님이 아직 연결하지 않았어요`
    if (onReinvite && room.status === "거주 중") {
      actionLabel = "다시 초대하기"
      onAction = onReinvite
    }
  } else if (room.connection === "거절됨") {
    message = `${them} 님이 초대를 거절했어요`
    if (onReinvite && room.status === "거주 중") {
      actionLabel = "다시 초대하기"
      onAction = onReinvite
    }
  } else if (room.optedOut && room.connection !== "연결됨") {
    message = `${them} 님이 문자를 그만 받기로 했어요`
  }

  if (!message) return null
  return (
    <div role="note" className={bar}>
      <User size={13} className="shrink-0 text-hint" aria-hidden />
      <span>{message}</span>
      {actionLabel && onAction && (
        <button type="button" className={actionLink} onClick={onAction}>
          {actionLabel}
        </button>
      )}
    </div>
  )
}
