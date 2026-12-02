import { ChevronRight } from "lucide-react"
import { Button } from "@/components/ui/button"
import { cn } from "cn"

export function HomeActionRow({
  label,
  count,
  attention = false,
  opensDialog = false,
  onClick,
}: {
  label: string
  count?: number
  attention?: boolean
  opensDialog?: boolean
  onClick: () => void
}) {
  return (
    <Button
      variant="ghost"
      className="h-auto min-h-12 w-full justify-between gap-3 rounded-none px-3.5 text-left focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand"
      aria-label={count === undefined ? label : `${label} ${count}건`}
      aria-haspopup={opensDialog ? "dialog" : undefined}
      onClick={onClick}
    >
      <span className="min-w-0 font-semibold text-ink [overflow-wrap:anywhere]">
        {label}
      </span>
      <span className="flex shrink-0 items-center gap-2 text-sub">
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
    </Button>
  )
}
