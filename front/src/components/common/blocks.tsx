import type { ReactNode } from "react"
import { House, ClipboardCheck } from "lucide-react"
import { Badge } from "@/components/ui/badge"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import type { Event } from "@/data/demo"
import { recordTimeMs } from "@/lib/repair-rules"
import {
  plainText,
  statusText,
  statusTone,
  dropCheck,
  type StatusTone,
} from "@/lib/plain-words"
import { sideText } from "@/lib/words"

// 상태 꼬리표. 색은 상태 표시(statusTone)만 쓰고, 오래 멈춘 건은 부르는 쪽이 tone="stale"로 알려요.
// 끝남 꼬리표는 앞에 ✓를 그리므로 글 안의 ✓는 빼요(✓가 두 번 보이지 않게).
export function Status({
  children,
  tone,
}: {
  children: ReactNode
  tone?: StatusTone
}) {
  const parts = Array.isArray(children) ? children : [children]
  const plain = parts.every(
    (p) => typeof p === "string" || typeof p === "number",
  )
  const t = plain ? parts.join("") : String(children)
  const toneOf = tone ?? statusTone(t)
  if (plain) children = dropCheck(statusText(t), toneOf)
  return (
    <Badge variant="secondary" className={`status ${toneOf}`}>
      {children}
    </Badge>
  )
}
// 진행 단계 표시: current보다 앞은 끝난 단계, current는 지금 단계예요(-1이면 시작 전).
export function Stepper({
  steps,
  current,
  label,
}: {
  steps: string[]
  current: number
  label: string
}) {
  return (
    <ol className="svc-stepper" aria-label={label}>
      {steps.map((s, i) => (
        <li
          key={s}
          className={
            i < current ? "is-done" : i === current ? "is-current" : ""
          }
          aria-current={i === current ? "step" : undefined}
        >
          <span className="svc-stepper-dot" aria-hidden>
            {i < current ? "✓" : i + 1}
          </span>
          <span>{s}</span>
        </li>
      ))}
    </ol>
  )
}
export function Logo() {
  return (
    <div className="brand">
      <span className="logo-mark">
        <House size={20} />
        <span />
      </span>
      <div>
        HomeStamp<small>홈스탬프 · 함께 확인한 우리 집 기록</small>
      </div>
    </div>
  )
}
export function Panel({
  title,
  children,
  action,
  className = "",
  bare = false,
}: {
  title: ReactNode
  children: ReactNode
  action?: ReactNode
  className?: string
  // 다른 카드 안의 한 칸으로 넣을 때: 카드 테두리 없이 작은 제목만(예: 수리비 카드 안의 "낸 돈"·"나누기")
  bare?: boolean
}) {
  if (bare)
    return (
      <section className={`space-y-3 ${className}`}>
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-base font-bold text-ink">{title}</h3>
          {action}
        </div>
        {children}
      </section>
    )
  return (
    <Card className={`panel ${className}`}>
      <CardHeader className="panel-head">
        <CardTitle>{title}</CardTitle>
        {action}
      </CardHeader>
      <CardContent>{children}</CardContent>
    </Card>
  )
}
export function Art({
  art = "wall",
  src,
  large = false,
}: {
  art?: string
  src?: string
  large?: boolean
}) {
  return src ? (
    <img
      className={`record-photo ${large ? "large" : ""}`}
      src={src}
      alt="사용자가 첨부한 상태 기록"
      loading="lazy"
      decoding="async"
    />
  ) : (
    <div
      className={`photo-art ${art} ${large ? "large" : ""}`}
      role="img"
      aria-label="상태 사진 예시"
    />
  )
}
export function Empty({ text }: { text: string }) {
  return (
    <div className="empty">
      <ClipboardCheck size={30} />
      <p>{text}</p>
    </div>
  )
}
// 경과(행동 기록): 최신순. 같은 사람이 같은 시각에 남긴 연관 행동은 한 카드로 묶어요.
// stripTitle: 수리 건 경과에서는 앞에 붙은 수리 건 제목을 떼고 '행동 · 내용'만 보여 줘요.
// 날짜 머리말(오늘·어제·날짜)과 시각만 따로 보여 줘요. 읽을 수 없는 시각은 원문 그대로.
const dayKey = (ms?: number) =>
  ms === undefined
    ? ""
    : new Date(ms).toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" })
function dayLabel(key: string) {
  if (!key) return "날짜 정보 없음"
  const today = dayKey(Date.now()),
    yesterday = dayKey(Date.now() - 864e5)
  if (key === today) return "오늘"
  if (key === yesterday) return "어제"
  const [y, m, d] = key.split("-").map(Number)
  return `${y}년 ${m}월 ${d}일`
}
const timeLabel = (ms: number | undefined, raw: string) =>
  ms === undefined
    ? raw
    : new Date(ms).toLocaleTimeString("ko-KR", {
        timeZone: "Asia/Seoul",
        hour: "numeric",
        minute: "2-digit",
      })

// 경과(행동 기록): 시간순(최신이 위)이고 날짜별로 묶어요. 같은 사람이 같은 시각에 남긴 연관 행동은 한 카드로 묶어요.
// stripTitle: 수리 건 경과에서는 앞에 붙은 수리 건 제목을 떼요. 호실 전체 경과에서는 어떤 기록의 일인지 제목을 작은 표로 보여 줘요.
// 기록 문장은 바꾸지 않고 화면에서만 쉬운 말로(부록 A). 원문은 title로 남겨요.
// compact: 홈처럼 좁은 곳에서 카드 없이 세로 선 하나에 점과 글로 잇는 가벼운 모양(내용·건수는 같아요)
export function Timeline({
  events,
  stripTitle,
  compact,
}: {
  events: Event[]
  stripTitle?: string
  compact?: boolean
}) {
  const sorted = events
    .map((e, i) => ({ e, i, t: recordTimeMs(e.at) }))
    .sort((a, b) => (b.t ?? 0) - (a.t ?? 0) || a.i - b.i)
  type Item = {
    id: string
    subject?: string
    action: string
    detail: string
    original: string
  }
  const days: {
    key: string
    groups: {
      key: string
      by: string
      at: string
      time: string
      items: Item[]
    }[]
  }[] = []
  for (const { e, t } of sorted) {
    let body =
      stripTitle && e.text.startsWith(stripTitle + " · ")
        ? e.text.slice(stripTitle.length + 3)
        : e.text
    let subject: string | undefined
    // 서버 경과 줄은 대상 이름을 글자와 따로 둬요(http-timeline). 상세(stripTitle)에서는 대상 이름을 보이지 않아요
    if (e.subject !== undefined) {
      if (!stripTitle) subject = e.subject
    } else if (!stripTitle && e.target) {
      const [first, ...others] = body.split(" · ")
      if (others.length) {
        subject = first
        body = others.join(" · ")
      }
    }
    const [action, ...rest] = plainText(body).split(" · ")
    const item: Item = {
      id: e.id,
      subject,
      action,
      detail: rest.join(" · "),
      original: e.text,
    }
    const dk = dayKey(t)
    let day = days.at(-1)
    if (!day || day.key !== dk) {
      day = { key: dk, groups: [] }
      days.push(day)
    }
    const last = day.groups.at(-1)
    if (last && last.by === e.by && last.at === e.at) last.items.push(item)
    else
      day.groups.push({
        key: e.id,
        by: e.by,
        at: e.at,
        time: timeLabel(t, e.at),
        items: [item],
      })
  }
  if (!events.length) return <Empty text="아직 남긴 행동 기록이 없어요." />
  return (
    <div className="timeline history-days">
      {days.map((d, di) => (
        <section key={d.key || "none"} className="history-day">
          <h4 className="history-day-label">{dayLabel(d.key)}</h4>
          <ol
            className={
              compact
                ? "m-0 ml-1 flex list-none flex-col gap-3.5 border-l border-line p-0"
                : "history-list"
            }
          >
            {d.groups.map((g, gi) => (
              <li
                className={compact ? "relative flex pl-4" : "history-card"}
                key={g.key}
              >
                {/* 맨 위(가장 최근) 기록의 점만 초록으로 칠해 위가 최신임을 보여요 */}
                <span
                  className={
                    (compact
                      ? "absolute top-[7px] -left-[5px] size-[9px] rounded-full border-2 border-line-strong bg-white"
                      : "event-dot") +
                    (di === 0 && gi === 0 ? " latest-dot" : "")
                  }
                  aria-hidden
                />
                <div className="min-w-0 flex-1">
                  <div className="history-meta">
                    {di === 0 && gi === 0 && (
                      <span className="sr-only">가장 최근 기록</span>
                    )}
                    <span className="history-who">
                      {g.by === "서버 자동" || g.by === "운영"
                        ? g.by
                        : sideText(g.by)}
                    </span>
                    <time title={g.at}>{g.time}</time>
                  </div>
                  {g.items.map((it) => (
                    <div
                      className="history-entry"
                      key={it.id}
                      title={it.original}
                    >
                      {it.subject && (
                        <span className="history-subject">{it.subject}</span>
                      )}
                      <strong>{it.action}</strong>
                      {it.detail && <p>{it.detail}</p>}
                    </div>
                  ))}
                </div>
              </li>
            ))}
          </ol>
        </section>
      ))}
    </div>
  )
}
export function Choice({
  value,
  onChange,
  values,
  label,
  disabled,
  placeholder,
}: {
  value: string
  onChange: (v: string) => void
  // 글자 그대로 고르거나, 보이는 이름이 겹칠 수 있으면 { value: id, label: 이름 }으로 넘겨요
  values: (string | { value: string; label: string })[]
  label: string
  disabled?: boolean
  // 값이 비어 있을 때(아직 고르지 않음) 보일 글자
  placeholder?: string
}) {
  const options = values.map((v) =>
    typeof v === "string" ? { value: v, label: v } : v,
  )
  return (
    <Select
      value={value}
      onValueChange={(v) => v && onChange(v)}
      disabled={disabled}
    >
      <SelectTrigger className="w-full" aria-label={label}>
        <SelectValue>
          {options.find((o) => o.value === value)?.label ??
            (value || placeholder)}
        </SelectValue>
      </SelectTrigger>
      <SelectContent>
        {options.map((o) => (
          <SelectItem key={o.value} value={o.value}>
            {o.label}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  )
}
