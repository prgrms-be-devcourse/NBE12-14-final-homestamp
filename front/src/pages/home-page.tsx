import type { ComponentProps } from "react"
import { HomeDashboard } from "@/components/common/home-dashboard"

// S-03 홈(호실 요약). 처음 쓰는 사람에게는 입주 점검 시작 안내를 보여 줘요(하자 등록은 머리말 같은 자리에 고정).
type HomePageProps = ComponentProps<typeof HomeDashboard> & {
  // 입주 점검을 시작할 수 있고 아직 남긴 기록이 없을 때
  showFirstSteps: boolean
  onStartInspection?: () => void
}
export function HomePage({
  showFirstSteps,
  onStartInspection,
  ...dashboard
}: HomePageProps) {
  const startInspection = showFirstSteps ? onStartInspection : undefined
  return (
    <HomeDashboard
      {...dashboard}
      key={dashboard.room.id}
      nextStep={startInspection ? () => "입주 점검 시작" : dashboard.nextStep}
      nextAction={
        startInspection ? () => startInspection : dashboard.nextAction
      }
    />
  )
}
