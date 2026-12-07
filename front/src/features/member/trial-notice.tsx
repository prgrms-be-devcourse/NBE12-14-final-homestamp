import type { ReactNode } from "react"
import { Notice } from "@/components/common/notice"
import { TRIAL_NOTICE_LINES, TRIAL_NOTICE_TITLE } from "@/lib/trial-notice"

// 교육용 체험 운영 안내 상자(v0.6, decisions 2026-12-07). 문구와 지우는 때는 lib/trial-notice.ts

// 로그인·가입 탭 아래(휴대폰 번호 칸보다 먼저)와 /rights에 두는 상자. 체크 칸·버튼은 두지 않아요(동의 항목처럼 보이지 않게).
// children: 가입 전 화면에서 개인정보 처리 안내·문의 창구(/rights)로 잇는 줄. /rights 자신에서는 없어요(rights-guide와 서로 부르지 않게 부르는 쪽이 넣어요)
export function TrialNotice({
  className,
  children,
}: {
  className?: string
  children?: ReactNode
}) {
  return (
    <Notice tone="amber" className={className}>
      <div data-testid="trial-notice" className="space-y-1">
        <p className="m-0 font-semibold">{TRIAL_NOTICE_TITLE}</p>
        {TRIAL_NOTICE_LINES.map((x) => (
          <p key={x} className="m-0">
            {x}
          </p>
        ))}
        {children}
      </div>
    </Notice>
  )
}
