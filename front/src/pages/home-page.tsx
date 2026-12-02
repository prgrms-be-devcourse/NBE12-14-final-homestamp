import type { ComponentProps } from "react"
import { ClipboardCheck } from "lucide-react"
import { Button } from "@/components/ui/button"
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
  const showBanner = Boolean(showFirstSteps && onStartInspection)
  return (
    <>
      {showBanner && (
        <div className="first-steps">
          <div>
            <strong>입주 점검을 먼저 시작해 보세요</strong>
            <p className="muted">
              입주 당시 상태를 남겨 두면 퇴거 때 한눈에 비교할 수 있어요.
            </p>
          </div>
          <div className="first-steps-actions">
            <Button onClick={onStartInspection}>
              <ClipboardCheck />
              입주 점검 시작
            </Button>
          </div>
        </div>
      )}
      <HomeDashboard {...dashboard} hideNextStep={showBanner} />
    </>
  )
}
