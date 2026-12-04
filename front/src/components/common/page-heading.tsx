import type { ReactNode } from "react"

// 슬림 화면 머리말: 제목 (+ 선택적 상태 칩) + 한 줄 설명 + 핵심 버튼 최대 1개
export function PageHeading({
  title,
  greeting,
  badge,
  intro,
  keepIntroOnMobile = false,
  action,
}: {
  title?: string
  greeting?: boolean
  badge?: ReactNode
  intro?: string
  keepIntroOnMobile?: boolean
  action?: ReactNode
}) {
  return (
    <div className="page-heading">
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1.5">
          <h1>
            {title}
            {greeting && <span className="greeting-dot">.</span>}
          </h1>
          {badge}
        </div>
        {intro && (
          <p className={keepIntroOnMobile ? undefined : "max-md:hidden"}>
            {intro}
          </p>
        )}
      </div>
      {action && <div className="heading-actions">{action}</div>}
    </div>
  )
}
