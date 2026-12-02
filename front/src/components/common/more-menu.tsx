import { useEffect, useRef, useState, type ComponentType } from "react"
import { ChevronDown, MoreHorizontal } from "lucide-react"
import { cn } from "cn"
import { Button } from "@/components/ui/button"

export interface MenuItem {
  key: string
  label: string
  icon?: ComponentType<{ size?: number; "aria-hidden"?: boolean }>
  onSelect: () => void
}

// 작은 '더 보기'(⋯) 메뉴: 기록 카드 안의 보조 행동(고치기 · 사진 추가 등)을 모아요.
// 메뉴 바깥을 누르거나(마우스·터치) Esc를 누르면 닫혀요. 항목이 없으면 아무것도 그리지 않아요.
export function MoreMenu({
  items,
  label = "더 보기",
  showLabel = false,
  className,
}: {
  items: MenuItem[]
  label?: string
  showLabel?: boolean
  className?: string
}) {
  const [open, setOpen] = useState(false)
  const ref = useRef<HTMLDivElement>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const menuRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    menuRef.current
      ?.querySelector<HTMLButtonElement>('[role="menuitem"]')
      ?.focus()
    const away = (e: PointerEvent) => {
      if (!ref.current?.contains(e.target as Node)) setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setOpen(false)
        triggerRef.current?.focus()
        return
      }
      if (e.key === "Tab") {
        setOpen(false)
        return
      }
      if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return
      const buttons = Array.from(
        menuRef.current?.querySelectorAll<HTMLButtonElement>(
          '[role="menuitem"]',
        ) ?? [],
      )
      if (!buttons.length) return
      e.preventDefault()
      const idx = buttons.indexOf(document.activeElement as HTMLButtonElement)
      const next =
        e.key === "Home"
          ? 0
          : e.key === "End"
            ? buttons.length - 1
            : e.key === "ArrowDown"
              ? (idx + 1) % buttons.length
              : (idx - 1 + buttons.length) % buttons.length
      buttons[next]?.focus()
    }
    document.addEventListener("pointerdown", away)
    document.addEventListener("keydown", onKey)
    return () => {
      document.removeEventListener("pointerdown", away)
      document.removeEventListener("keydown", onKey)
    }
  }, [open])
  if (!items.length) return null
  return (
    <div ref={ref} className={cn("relative", className)}>
      {showLabel ? (
        <Button
          ref={triggerRef}
          type="button"
          variant="outline"
          className="gap-1.5"
          aria-haspopup="menu"
          aria-expanded={open}
          onClick={() => setOpen((v) => !v)}
        >
          {label}
          <ChevronDown
            size={15}
            className={cn(
              "text-sub transition-transform duration-150",
              open && "rotate-180",
            )}
            aria-hidden
          />
        </Button>
      ) : (
        <Button
          ref={triggerRef}
          type="button"
          variant="ghost"
          size="icon-lg"
          className="rounded-[10px] text-sub"
          aria-label={label}
          aria-haspopup="menu"
          aria-expanded={open}
          onClick={() => setOpen((v) => !v)}
        >
          <MoreHorizontal aria-hidden />
        </Button>
      )}
      {open && (
        <div
          ref={menuRef}
          role="menu"
          className="absolute top-full right-0 z-20 mt-1 flex w-max min-w-40 max-w-[min(15rem,calc(100vw-2rem))] flex-col overflow-hidden rounded-[12px] border border-line bg-white shadow-[0_8px_24px_#1f2a3314]"
        >
          {items.map((it) => (
            <button
              key={it.key}
              type="button"
              role="menuitem"
              className="flex min-h-11 w-full items-center justify-between gap-2.5 border-t border-line px-4 py-2 text-left text-[15px] text-ink first:border-t-0 hover:bg-hover focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand"
              onClick={() => {
                setOpen(false)
                it.onSelect()
              }}
            >
              <span>{it.label}</span>
              {it.icon && <it.icon size={16} aria-hidden />}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}
