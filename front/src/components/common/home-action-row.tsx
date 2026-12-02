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
      className="flex min-h-12 w-full cursor-pointer items-center justify-between gap-2 border-0 bg-transparent px-4 py-2.5 text-left text-sm transition-colors hover:bg-hover focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand sm:grid sm:grid-cols-[minmax(0,1fr)_minmax(0,auto)_minmax(0,1fr)]"
      aria-label={hint ? `${baseLabel} · ${hint}` : baseLabel}
      aria-haspopup={opensDialog ? "dialog" : undefined}
      onClick={onClick}
    >
      <span className="hidden sm:block" aria-hidden />
      <span className="flex min-w-0 flex-wrap items-baseline gap-x-2 gap-y-0.5 sm:justify-center sm:text-center">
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
