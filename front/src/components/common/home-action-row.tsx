import { ChevronRight } from "lucide-react"
import { cn } from "cn"

export function HomeActionRow({
  label,
  hint,
  count,
  attention = false,
  opensDialog = false,
  onClick,
}: {
  label: string
  hint?: string
  count?: number
  attention?: boolean
  opensDialog?: boolean
  onClick: () => void
}) {
  const baseLabel = count === undefined ? label : `${label} ${count}건`
  return (
    <button
      type="button"
      className="grid min-h-12 w-full cursor-pointer grid-cols-[minmax(0,1fr)_minmax(0,auto)_minmax(0,1fr)] items-center gap-2 border-0 bg-transparent px-4 py-2.5 text-sm transition-colors hover:bg-hover focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand"
      aria-label={hint ? `${baseLabel} · ${hint}` : baseLabel}
      aria-haspopup={opensDialog ? "dialog" : undefined}
      onClick={onClick}
    >
      <span aria-hidden />
      <span className="flex min-w-0 flex-wrap items-baseline justify-center gap-x-2 gap-y-0.5 text-center">
        <span className="font-semibold text-ink [overflow-wrap:anywhere]">
          {label}
        </span>
        {hint && (
          <span className="text-xs font-medium text-turn-ink">{hint}</span>
        )}
      </span>
      <span className="flex shrink-0 items-center justify-end gap-2 justify-self-end text-sub">
        {count !== undefined && (
          <span
            className={cn(
              "rounded-full px-2 py-0.5 text-xs font-semibold tabular-nums",
              attention && "bg-turn-soft text-turn-ink",
            )}
          >
            {`${count}건`}
          </span>
        )}
        <ChevronRight size={16} className="text-faint" aria-hidden />
      </span>
    </button>
  )
}
