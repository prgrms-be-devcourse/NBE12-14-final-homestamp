import { cn } from "cn"
import type { Page } from "@/lib/router"

// 통합된 4탭 안에서 세부 화면(예: 수리 진행 / 수리비·부담)을 전환하는 슬림 세그먼트 바
// 누르면 주소가 바뀌는 화면 이동이라 tablist가 아니라 nav + aria-current로 둔다(옆 메뉴·탭바와 같게)
export function SubTabs({
  items,
  value,
  badges,
  onChange,
}: {
  items: readonly { id: Page; label: string }[]
  value: Page
  badges?: Partial<Record<Page, number>>
  onChange: (page: Page) => void
}) {
  return (
    <nav
      aria-label="세부 메뉴"
      className="mb-5 inline-grid max-w-full auto-cols-fr grid-flow-col gap-1 overflow-x-auto rounded-[12px] border border-line bg-white p-1 shadow-[0_1px_2px_#1f2a3308] [scrollbar-width:none] max-md:grid max-md:w-full [&::-webkit-scrollbar]:hidden"
    >
      {items.map((item) => {
        const active = item.id === value
        const badge = badges?.[item.id] ?? 0
        return (
          <button
            key={item.id}
            type="button"
            aria-current={active ? "page" : undefined}
            onClick={() => onChange(item.id)}
            className={cn(
              "inline-flex min-h-9 min-w-[96px] max-md:min-h-11 items-center justify-center gap-1.5 rounded-[9px] px-3.5 text-sm font-semibold whitespace-nowrap transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand max-md:min-w-0",
              active
                ? "bg-brand text-white shadow-[0_1px_2px_#1f2a3318]"
                : "text-sub hover:bg-hover hover:text-ink",
            )}
          >
            {item.label}
            {badge > 0 && (
              <span
                className={cn(
                  "inline-flex h-5 min-w-5 items-center justify-center rounded-full px-1.5 text-xs leading-none font-bold tabular-nums",
                  active
                    ? "bg-white/20 text-white"
                    : "bg-turn-soft text-turn-ink",
                )}
              >
                {badge}
              </span>
            )}
          </button>
        )
      })}
    </nav>
  )
}
