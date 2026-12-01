import { SentLine } from "@/components/common/sent-line"
import type { sessionOf } from "@/lib/inspection-rules"

// 내가 보낸 점검 확인 요청(INSPECTION_CONFIRM)의 통지 상태 한 줄(06 NOTI-4a·4b·6b, #736).
// 기준 측의 [점검 확인 요청]과 상대가 더한 하자의 확인 요청(방향마다 하나)이 모두 같은 종류·대상(그 점검)이고,
// 목록에는 내 측 요청만 와서 한 줄이면 돼요. 서버에서 받은 점검일 때만 그려요(자리표 ID는 서버 목록과 맞지 않음)
export function InspectionSentLine({
  session,
  className,
}: {
  session: ReturnType<typeof sessionOf>
  className?: string
}) {
  const id = session?.server?.id
  if (!id) return null
  return (
    <SentLine
      kind="INSPECTION_CONFIRM"
      target={{ kind: "INSPECTION", id }}
      className={className}
    />
  )
}
