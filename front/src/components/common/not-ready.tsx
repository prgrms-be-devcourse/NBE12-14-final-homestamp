import type { ReactNode } from "react"
import { cn } from "cn"

// 아직 서버에 연결되지 않은 기능을 누르기 전에 알려요(테스트 피드백 10).
// 누른 뒤 "아직 서버에 연결되지 않은 기능이에요." 오류를 보는 대신, 처음부터 흐린 버튼과 "준비 중" 꼬리표로 보여요
export function ReadyTag({ className }: { className?: string }) {
  return (
    <span
      className={cn(
        "inline-flex h-6 items-center rounded-full bg-tag px-2 text-xs font-bold text-sub",
        className,
      )}
    >
      준비 중
    </span>
  )
}

// ready가 아니면 안의 버튼·입력을 모두 누를 수 없게 해요(fieldset disabled). 배치는 그대로예요
export function NotReady({
  ready,
  note,
  children,
}: {
  ready: boolean
  // 무엇이 준비 중인지 한 줄(예: "지불 기록은 준비 중이에요")
  note?: string
  children: ReactNode
}) {
  if (ready) return <>{children}</>
  return (
    <fieldset
      disabled
      // 버튼이 아닌 눌리는 것(role=button 등)도 막아요. 브라우저는 막힌 버튼의 클릭을 보내지 않지만 한 번 더 막아요
      onClickCapture={(e) => {
        e.preventDefault()
        e.stopPropagation()
      }}
      className="m-0 min-w-0 border-0 p-0 [&_button]:cursor-not-allowed"
    >
      {note && (
        <p className="mb-2 flex items-center gap-2 text-[13px] text-sub">
          <ReadyTag />
          {note}
        </p>
      )}
      {children}
    </fieldset>
  )
}
