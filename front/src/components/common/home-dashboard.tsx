import type { ReactNode } from "react"
import { Camera, ChevronRight, EyeOff, Plus } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Art } from "@/components/common/blocks"
import { EmptyState } from "@/components/common/states"
import { HousePlan, type PlanSpot } from "@/components/common/house-plan"
import { Stamp } from "@/components/common/stamp"
import type { HomeStaleRepair } from "@/api/answers"
import type { Event, Notice, Repair, Role, Room } from "@/data/demo"
import type { Page } from "@/lib/router"
import { theirWaits } from "@/lib/turn"
import { isAlone } from "@/lib/repair-rules"
import { hasUnsettledMoney } from "@/lib/service-rules"
import {
  moneySettled,
  nextForMe,
  repairStage,
  type ServerMoneyView,
} from "@/lib/repair-stage"
import { beforePhotos } from "@/features/repair/record-photos"
import { beforeMasks } from "@/lib/photo-privacy"
import { showUnavailable } from "@/lib/photos"
import { cn } from "cn"
import {
  dropCheck,
  statusText,
  statusTone,
  type StatusTone,
} from "@/lib/plain-words"
import { planArea } from "@/lib/plan-area"
import {
  daysSince,
  lastActivity,
  moneyLabel,
  staleReason,
} from "@/lib/activity"
import { connectionText } from "@/lib/workflows"

// ── 상태 표시(index.css 토큰 주석, lib/plain-words statusTone) ──
// 꼬리표: 내 차례 = 주황 채운 점, 아직 안 끝남 = 노랑 빈 원, 오래 멈춤 = 회색 점선, 진행 중 = 남색 빈 원, 끝남 = 초록 ✓.
// 색만으로 나누지 않게 점 모양과 글이 늘 함께 가요.

// 작은 상태 꼬리표(수리 줄 · 수리 상세 세 줄). 색 규칙은 Status와 같고 크기만 작게.
// raw: 받은 문구를 그대로(쉬운 말 바꾸기 없이). tone: 오래 멈춤처럼 글만으로 알 수 없는 상태를 부르는 쪽이 정해요.
export function StatusTag({
  children,
  className,
  raw,
  tone,
}: {
  children: string
  className?: string
  raw?: boolean
  tone?: StatusTone
}) {
  const toneOf = tone ?? statusTone(children)
  return (
    <span
      className={cn("status status-tag whitespace-nowrap", toneOf, className)}
    >
      {dropCheck(raw ? children : statusText(children), toneOf)}
    </span>
  )
}

// '내 차례 · ○○' 주황 꼬리표(수리 줄 · 수리 상세 제목 옆). 주황은 이 뜻에만 써요.
export function TurnBadge({
  children,
  className,
}: {
  children: ReactNode
  className?: string
}) {
  return (
    <span
      className={cn(
        "inline-flex h-[22px] items-center gap-1.5 self-start rounded-full bg-turn-soft px-[9px] text-xs leading-none font-bold whitespace-nowrap text-turn-ink before:size-1.5 before:rounded-full before:bg-turn before:content-['']",
        className,
      )}
    >
      {children}
    </span>
  )
}

// 작은 점(꼬리표가 아닌 한 줄 글 앞에 붙여요)
function ToneDot({ tone }: { tone: StatusTone }) {
  if (tone === "done") return null
  return (
    <span
      aria-hidden
      className={cn(
        "size-2 flex-none rounded-full",
        tone === "turn" && "bg-turn",
        tone === "wait" && "border-[1.5px] border-wait bg-wait-soft",
        tone === "stale" && "border-[1.5px] border-dashed border-stale",
        tone === "progress" && "border-[1.5px] border-brand",
      )}
    />
  )
}

// 수리 건 한 줄(시안 B2): 왼쪽에 구역과 확인 표시, 가운데에 제목 + 색 꼬리표 하나 + 회색 한 줄, 오른쪽 화살표.
// 색 꼬리표는 지금 핵심 하나만: 내 차례 > (부르는 쪽이 준) 오래 멈춤 > 지금 단계(lib/repair-stage).
// 회색 줄도 한 가지만 써요. 하자·수리·수리비 세 줄은 상세(08 1장)에서 따로 보여요.
// 홈에서 바로 누르는 버튼은 홈 API가 줄마다 누를 수 있는 행동을 주면 켜요(지금은 화살표만, 08 0장 원칙 6).
export function RepairListItem({
  r,
  onOpen,
  extra,
  thumb,
  role,
  stale,
  action,
  alone,
  ago,
  serverMoney,
}: {
  r: Repair
  onOpen: () => void
  extra?: ReactNode
  thumb?: ReactNode
  role?: Role
  // 오래 멈춘 건이면 그 글(예: "고치는 중 · 18일째 새 기록 없음")
  stale?: string
  // 줄 오른쪽 버튼(진행 상황 묻기 등). 있으면 화살표 대신 둬요
  action?: ReactNode
  // 그 호실에 아직 상대가 없으면 확인 기다림을 보이지 않아요
  alone?: boolean
  // 마지막 기록이 언제였나(예: "오늘", "3일 전"). 카드 오른쪽 위에 작게
  ago?: string
  // 처리 완료 건의 "정리 남음"/"끝남"을 서버 moneyLeft로 고를 때(수리 목록, #778). 없으면 화면 계산
  serverMoney?: ServerMoneyView
}) {
  const turn = role ? nextForMe(r, role) : undefined
  // 상대의 답을 기다리는 요청(서버 목록 waiting, 06 4-6). 목업은 없음
  const waits = role ? theirWaits(r, role) : []
  const stage = repairStage(r, alone, serverMoney)
  const done = r.status === "처리 완료"
  const lead: { tone: StatusTone; text: string } = turn
    ? { tone: "turn", text: `내 차례 · ${statusText(turn)}` }
    : stale
      ? { tone: "stale", text: stale }
      : stage
  // 회색 줄은 한 가지만: 누구 답을 기다리는지 > (내 차례면) 지금 단계 > 수리비
  const money = moneyLabel(r)
  const moneyNote = done
    ? moneySettled(r)
      ? "✓ 수리비 정함"
      : undefined
    : money !== "미정"
      ? `수리비 ${statusText(money)}`
      : undefined
  const area = r.zone.split(" · ")[0] || r.zone
  // 사진이 있는 줄은 왼쪽 구역 칸 대신 사진이 오니 구역을 회색 줄 앞에 써요
  // 어디(부위)는 제목 위, 지금 단계는 꼬리표, 그 밖의 한 가지는 꼬리표 옆 회색 글로 나눠요(테스트 피드백 17)
  const rest = waits[0] ?? (turn || stale ? stage.text : moneyNote) ?? ""
  const label = [lead.text, r.title, r.zone, rest, ago && `마지막 기록 ${ago}`]
    .filter(Boolean)
    .join(". ")
  const body = (
    <>
      {thumb ? null : (
        <span className="flex w-12 flex-none flex-col items-start gap-1.5">
          <span
            className={cn(
              "text-[13px] font-extrabold",
              turn ? "text-turn-ink" : "text-sub",
            )}
          >
            {area}
          </span>
          {r.ack === "확인됨" && <Stamp seed={r.id} size={38} />}
        </span>
      )}
      <span className="flex min-w-0 flex-1 flex-col gap-1">
        {thumb && (
          <span className="flex items-baseline justify-between gap-2">
            <small className="truncate text-[13px] text-sub">
              {r.zone.replace(" · ", " › ")}
            </small>
            {ago && (
              <small className="flex-none text-xs text-faint">{ago}</small>
            )}
          </span>
        )}
        <strong className="text-base leading-snug font-bold text-ink [overflow-wrap:anywhere]">
          {r.title}
        </strong>
        <span className="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1">
          <StatusTag raw tone={lead.tone} className="font-bold">
            {lead.text}
          </StatusTag>
          {rest && <small className="text-[13px] text-hint">{rest}</small>}
        </span>
        {extra && <span className="mt-1 flex flex-wrap gap-1">{extra}</span>}
      </span>
    </>
  )
  // 카드는 모두 흰 바탕, 내 차례만 주황 테두리
  const shell = cn(
    "flex w-full items-center gap-3 rounded-[12px] bg-white px-3 py-3.5 text-left",
    turn
      ? "shadow-[inset_0_0_0_1.5px_var(--color-turn-line)]"
      : "shadow-[inset_0_0_0_1px_var(--color-line)]",
  )
  const focus =
    "focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand"
  const chevron = (
    <ChevronRight
      size={18}
      className={cn("flex-none text-faint", thumb && "max-md:hidden")}
      aria-hidden
    />
  )
  if (!thumb && !action)
    return (
      <button
        type="button"
        className={cn(shell, focus, "hover:brightness-[0.985]")}
        onClick={onOpen}
        aria-label={label}
      >
        {body}
        {chevron}
      </button>
    )
  return (
    <div className={shell}>
      {thumb && (
        // !: 사진 갤러리의 옛 CSS(.gallery-compact 크기)보다 앞서게. 갤러리를 Tailwind로 옮기면 ! 를 지워요
        <div className="relative size-16 flex-none overflow-visible max-md:size-14 [&>*:first-child]:size-full! [&>*:first-child]:overflow-hidden [&>*:first-child]:rounded-[10px]">
          {thumb}
          {r.ack === "확인됨" && (
            <Stamp
              seed={r.id}
              size={30}
              className="absolute -right-2 -bottom-2 bg-white/85"
            />
          )}
        </div>
      )}
      <button
        type="button"
        className={cn(
          "flex min-w-0 flex-1 items-center gap-3 rounded-[10px] py-0.5 text-left",
          focus,
        )}
        onClick={onOpen}
        aria-label={label}
      >
        {body}
        {!action && chevron}
      </button>
      {action && <div className="flex-none">{action}</div>}
    </div>
  )
}

// 유튜브·인스타형 네모 카드(하자·수리 목록 & 호실 요약 최근 수리):
// 상단 4:3 대표 사진 + 사진 수·확인 표시, 하단 부위·제목 + 수리 상태 / 수리비 상태 태그를 나눠서 한눈에 보여줘요.
export function RepairGridCard({
  r,
  onOpen,
  extra,
  role,
  stale,
  alone,
  ago,
  serverMoney,
}: {
  r: Repair
  onOpen: () => void
  extra?: ReactNode
  role?: Role
  stale?: string
  alone?: boolean
  ago?: string
  // 처리 완료 건의 수리비 정리 남음/끝남을 서버 moneyLeft로 고를 때(#778). 없으면 화면 계산
  serverMoney?: ServerMoneyView
}) {
  const turn = role ? nextForMe(r, role) : undefined
  const waits = role ? theirWaits(r, role) : []
  const stage = repairStage(r, alone, serverMoney)
  const done = r.status === "처리 완료"
  const repairTag: { tone: StatusTone; text: string } = stale
    ? { tone: "stale", text: stale }
    : done
      ? { tone: "done", text: "수리 끝" }
      : stage
  const money = moneyLabel(r)
  const moneyUnsettled =
    done &&
    (serverMoney
      ? serverMoney.status === "ready" && serverMoney.repairIds.has(r.id)
      : hasUnsettledMoney(r))
  const moneyPending =
    done &&
    Boolean(
      serverMoney &&
      (serverMoney.status === "pending" ||
        (serverMoney.status === "ready" &&
          !serverMoney.repairIds.has(r.id) &&
          serverMoney.stale)),
    )
  const moneyTag: { tone: StatusTone; text: string } =
    moneyUnsettled && money === "합의됨"
      ? { tone: "wait", text: "합의 · 정산 남음" }
      : moneyPending && money === "합의됨"
        ? { tone: "progress", text: "수리비 확인 중" }
        : money === "합의됨" || money === "비용 없음"
          ? { tone: "done", text: statusText(money) }
          : money === "이견"
            ? { tone: "progress", text: statusText(money) }
            : { tone: "wait", text: statusText(money) }
  const payCount = r.payments?.length ?? 0
  const label = [
    turn && `내 차례 · ${statusText(turn)}`,
    r.title,
    r.zone,
    `수리 ${repairTag.text}`,
    `수리비 ${moneyTag.text}`,
    waits[0],
    ago && `마지막 기록 ${ago}`,
  ]
    .filter(Boolean)
    .join(". ")

  // 대표 사진 선택: 잘못 올린 사진·가린 사진은 뒤로 밀어 정상 사진이 먼저 보이게(PhotoGallery와 같은 기준)
  const photos = beforePhotos(r, false).main
  const masks = beforeMasks(r, false)
  const coverIndex = photos.findIndex((_, i) => !masks[i])
  const idx = coverIndex >= 0 ? coverIndex : 0
  const coverSrc = photos[idx]
  const coverMask = photos.length > 0 ? masks[idx] : undefined
  const totalPhotos = r.photos.length

  return (
    <button
      type="button"
      onClick={onOpen}
      aria-label={label}
      className={cn(
        "group flex h-full w-full flex-col overflow-hidden rounded-[14px] bg-white text-left transition-all hover:-translate-y-0.5 hover:shadow-[0_6px_18px_#1f2a3312] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand",
        turn
          ? "border-[1.5px] border-turn-line"
          : "border border-line hover:border-line-strong",
      )}
    >
      <div className="relative aspect-[4/3] w-full overflow-hidden border-b border-line/60 bg-soft">
        {coverSrc ? (
          coverMask ? (
            <span className="photo-masked size-full">
              <img
                src={coverSrc}
                alt=""
                aria-hidden
                className="size-full object-cover"
                onError={showUnavailable}
              />
              <span className="photo-masked-label">
                <EyeOff size={14} aria-hidden />
                개인정보 이유로 가림
              </span>
            </span>
          ) : (
            <img
              src={coverSrc}
              alt=""
              aria-hidden
              className="size-full object-cover transition-transform duration-200 group-hover:scale-[1.03]"
              onError={showUnavailable}
            />
          )
        ) : r.art ? (
          <div className="size-full [&_.photo-art]:size-full! [&_.photo-art]:rounded-none!">
            <Art art={r.art} large />
          </div>
        ) : (
          <div className="flex size-full flex-col items-center justify-center gap-1.5 text-xs text-sub">
            <Camera size={22} aria-hidden />
            <span>사진 없음</span>
          </div>
        )}
        {totalPhotos > 1 && (
          <span className="absolute bottom-2 left-2 rounded-full bg-[#1f2a33]/75 px-2.5 py-0.5 text-[11px] font-bold text-white backdrop-blur-xs">
            사진 {totalPhotos}장
          </span>
        )}
        {r.ack === "확인됨" && (
          <Stamp
            seed={r.id}
            size={36}
            className="absolute right-2 bottom-2 bg-white/90 shadow-xs"
          />
        )}
      </div>
      <div className="flex min-w-0 flex-1 flex-col gap-1.5 p-3.5">
        {turn && <TurnBadge>내 차례 · {statusText(turn)}</TurnBadge>}
        <div className="flex items-baseline justify-between gap-2">
          <small className="truncate text-[12px] font-medium text-sub">
            {r.zone.replace(" · ", " › ")}
          </small>
          {ago && (
            <small className="flex-none text-[11px] text-faint">{ago}</small>
          )}
        </div>
        <strong className="line-clamp-2 text-[15px] leading-snug font-bold text-ink [overflow-wrap:anywhere]">
          {r.title}
        </strong>
        <div className="mt-auto grid grid-cols-[38px_minmax(0,1fr)] items-center gap-x-2 gap-y-1.5 border-t border-line/70 pt-2.5">
          <span className="text-[11px] font-bold text-sub">수리</span>
          <div className="flex flex-wrap items-center gap-1.5">
            <StatusTag raw tone={repairTag.tone} className="font-bold">
              {repairTag.text}
            </StatusTag>
          </div>
          <span className="text-[11px] font-bold text-sub">수리비</span>
          <div className="flex flex-wrap items-center gap-1.5">
            <StatusTag raw tone={moneyTag.tone} className="font-bold">
              {moneyTag.text}
            </StatusTag>
            {payCount > 0 && (
              <small className="text-[11px] font-medium text-hint">
                지불 {payCount}건
              </small>
            )}
          </div>
          {waits[0] && (
            <small className="col-span-2 text-[11px] text-hint">
              {waits[0]}
            </small>
          )}
        </div>
        {extra && <div className="mt-1 flex flex-wrap gap-1">{extra}</div>}
      </div>
    </button>
  )
}

// 홈 묶음 제목(카드 테두리 없이 제목 + 오른쪽 링크)
function Group({
  title,
  action,
  children,
  id,
}: {
  title: string
  action?: ReactNode
  children: ReactNode
  id: string
}) {
  return (
    <section aria-labelledby={id} className="flex min-w-0 flex-col gap-2">
      <div className="flex items-baseline justify-between gap-3">
        <h2 id={id} className="m-0 text-base font-extrabold text-ink">
          {title}
        </h2>
        {action}
      </div>
      {children}
    </section>
  )
}
const linkBtn =
  "h-auto p-0 text-[13px] font-bold text-brand hover:text-brand-ink"

export interface HomeDashboardProps {
  role: Role
  room: Room
  rooms: Room[]
  repairs: Repair[]
  events: Event[]
  notices: Notice[]
  moneyLeft: Repair[]
  staleRepairs?: HomeStaleRepair[]
  readOnly: boolean
  nextStep: (room: Room) => string
  // 다음 할 일로 바로 가는 버튼(없으면 카드에 버튼 없이 문장만)
  nextAction?: (
    room: Room,
  ) => { label: string; onClick: () => void } | undefined
  // 이 계정이 그 호실에서 어느 쪽인지(사는 집 / 관리하는 호실 나누기)
  sideFor: (room: Room) => Role | undefined
  onOpenRepair: (id: string) => void
  onOpenRoom: (id: string) => void
  onGo: (p: Page) => void
  onNewRepair: () => void
  onNewRoom: () => void
  onOpenNotice: (n: Notice) => void
  moneyNotice: (r: Repair) => ReactNode
  thumb?: (r: Repair) => ReactNode
  // 맨 위 확인 카드(03 1-4, 08 12장). 주면 알림으로 만든 "내가 답할 일" 대신 이것을 그려요
  answerSlot?: ReactNode
  // 손볼 곳 평면도 아래에 붙일 우리 집 부위 목록 카드(ROOM-3)
  partsSlot?: ReactNode
  // 상단 첫 시작 배너가 이미 같은 행동을 보여 줄 때 '다음 할 일' 카드를 중복 표시하지 않아요
  hideNextStep?: boolean
}

// 홈(S-03, 시안 B): 내가 답할 일 → 집 평면도 → 오래 멈춘 수리 · 수리비 정리 · 최근 수리 → 지금 보는 호실.
// 휴대폰에서는 답할 일이 반드시 맨 위(08 12장). PC에서는 평면도와 호실을 오른쪽 칸에 둬요.
export function HomeDashboard(p: HomeDashboardProps) {
  const { role, room, rooms, repairs, events, notices, moneyLeft } = p
  const toAnswer = notices.filter((n) => !n.read)
  const staleInRoom = p.staleRepairs?.filter((r) => r.roomRecordId === room.id)
  const staleById = new Map(staleInRoom?.map((r) => [r.repairCaseId, r]))
  const stale = staleInRoom
    ? staleInRoom.flatMap(({ repairCaseId }) =>
        repairs.filter((r) => r.id === repairCaseId),
      )
    : repairs.filter((r) => !room.server && staleReason(r, events))
  const moneyIds = new Set(moneyLeft.map((r) => r.id))
  const staleIds = new Set(stale.map((r) => r.id))
  const recent = repairs
    .filter((r) => !staleIds.has(r.id) && !moneyIds.has(r.id))
    .slice(0, 4)
  const staleText = (r: Repair) => {
    const server = staleById.get(r.id)
    const last = server
      ? Date.parse(server.lastActionAt)
      : lastActivity(r, events)
    return `${daysSince(last)}일째 새 기록 없음`
  }
  // 평면도 점은 세 가지만: 내가 할 일 · 진행 중(오래 멈춤·수리비 남음 포함) · 끝남(수리 끝 + 수리비 정리 끝)
  const spots: PlanSpot[] = repairs.map((r) => ({
    area: planArea(r.zone),
    tone: nextForMe(r, role)
      ? "turn"
      : r.status === "처리 완료" && !moneyIds.has(r.id)
        ? "done"
        : "progress",
  }))
  const roomSection = (key: string, className: string) => (
    <RoomSection p={p} id={`home-room-${key}`} className={className} />
  )
  return (
    <div className="grid grid-cols-1 items-start gap-5 lg:grid-cols-[minmax(0,1.4fr)_minmax(320px,1fr)] lg:grid-rows-[auto_1fr] lg:gap-y-0">
      <div className="flex min-w-0 flex-col gap-5 empty:hidden lg:col-start-1 lg:row-start-1 lg:pb-5">
        {/* 내가 답할 일: 주황 = 내 차례. 확인 카드가 있으면 그것을 맨 위에(08 12장 "휴대폰에서는 반드시 맨 위") */}
        {p.answerSlot ?? (
          <section
            aria-labelledby="home-answer"
            className="flex min-w-0 flex-col gap-3 rounded-[14px] bg-white p-4 shadow-[inset_0_0_0_1.5px_var(--color-turn)]"
          >
            <div className="flex items-center gap-2.5">
              <span
                className={cn(
                  "inline-grid h-[34px] min-w-[34px] place-items-center rounded-full px-2 text-[17px] font-extrabold tabular-nums",
                  toAnswer.length ? "bg-turn text-white" : "bg-tag text-sub",
                )}
              >
                {toAnswer.length}
              </span>
              <h2
                id="home-answer"
                className="m-0 text-lg font-extrabold text-ink"
              >
                내가 답할 일
              </h2>
            </div>
            {toAnswer.length ? (
              <div className="flex flex-col gap-2">
                {toAnswer.slice(0, 5).map((n) => (
                  <button
                    type="button"
                    key={n.id}
                    className="flex min-h-14 w-full items-center gap-3 rounded-[12px] bg-white p-3 text-left shadow-[inset_0_0_0_1px_var(--color-turn-line)] hover:bg-turn-bg focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand"
                    onClick={() => p.onOpenNotice(n)}
                  >
                    <ToneDot tone="turn" />
                    <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                      <strong className="text-[15px] font-bold text-ink [overflow-wrap:anywhere]">
                        {n.title}
                      </strong>
                      <small className="text-[13px] text-sub">
                        {rooms.find((r) => r.id === n.roomId)?.name ?? ""} · 내
                        답을 기다려요
                      </small>
                    </span>
                    <ChevronRight
                      size={18}
                      className="flex-none text-faint"
                      aria-hidden
                    />
                  </button>
                ))}
                {toAnswer.length > 5 && (
                  <Button
                    variant="link"
                    className={linkBtn}
                    onClick={() => p.onGo("notifications")}
                  >
                    {toAnswer.length}건 모두 보기
                  </Button>
                )}
              </div>
            ) : (
              <p className="m-0 text-sm text-sub">
                지금 답할 일이 없어요. 상대가 확인을 요청하면 여기에 먼저 떠요.
              </p>
            )}
          </section>
        )}

        {/* 다음 할 일: 답할 일 바로 아래, 할 일이 있을 때만(테스트 피드백 9). 호실 이름·상태는 맨 위 머리말에 있어요 */}
        {!p.hideNextStep && <NextStepCard p={p} />}
      </div>

      {/* 손볼 곳 평면도 + 우리 집 부위 목록: 휴대폰은 답할 일 바로 아래, PC는 오른쪽 칸 */}
      {rooms.length > 0 && (
        <aside className="flex min-w-0 flex-col gap-5 lg:col-start-2 lg:row-start-1 lg:row-span-2">
          <section
            aria-labelledby="home-plan"
            className="flex min-w-0 flex-col gap-2.5"
          >
            <h2
              id="home-plan"
              className="m-0 text-base font-extrabold text-ink"
            >
              {room.name}에서 손볼 곳
            </h2>
            <HousePlan spots={spots} title={room.name} />
          </section>
          {p.partsSlot}
        </aside>
      )}

      {/* 수리 묶음 */}
      <div className="flex min-w-0 flex-col gap-5 lg:col-start-1 lg:row-start-2">
        {stale.length > 0 && (
          <Group id="home-stale" title="오래 멈춘 수리">
            <div className="flex flex-col gap-2">
              {stale.map((r) => (
                <RepairListItem
                  alone={isAlone(room)}
                  key={r.id}
                  r={r}
                  role={role}
                  stale={staleText(r)}
                  onOpen={() => p.onOpenRepair(r.id)}
                />
              ))}
            </div>
          </Group>
        )}
        {moneyLeft.length > 0 && (
          <Group
            id="home-money"
            title="수리비 정리가 남은 수리"
            action={
              <Button
                variant="link"
                className={linkBtn}
                onClick={() => p.onGo("money")}
              >
                수리비 보기
              </Button>
            }
          >
            <div className="flex flex-col gap-2">
              {moneyLeft.slice(0, 3).map((r) => (
                <div key={r.id} className="flex flex-col gap-2">
                  <RepairListItem
                    alone={isAlone(room)}
                    r={r}
                    role={role}
                    onOpen={() => p.onOpenRepair(r.id)}
                  />
                  {p.moneyNotice(r)}
                </div>
              ))}
            </div>
          </Group>
        )}
        <Group
          id="home-recent"
          title="최근 수리"
          action={
            repairs.length > 0 && (
              <Button
                variant="link"
                className={linkBtn}
                onClick={() => p.onGo("repairs")}
              >
                {repairs.length}건 모두 보기
              </Button>
            )
          }
        >
          {repairs.length ? (
            recent.length ? (
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                {recent.map((r) => (
                  <RepairGridCard
                    alone={isAlone(room)}
                    key={r.id}
                    r={r}
                    role={role}
                    onOpen={() => p.onOpenRepair(r.id)}
                  />
                ))}
              </div>
            ) : (
              <p className="m-0 text-sm text-sub">
                남은 수리는 모두 위에 있어요.
              </p>
            )
          ) : (
            <EmptyState
              title="아직 남긴 하자 기록이 없어요"
              description="고장이나 하자를 사진과 함께 남겨 두면 상대와 같은 기록을 볼 수 있어요."
            />
          )}
        </Group>
        {/* 호실이 아직 없을 때만 첫 호실 만들기 */}
        {!rooms.length && roomSection("m", "")}
      </div>
    </div>
  )
}

// "새로 답할 일이 없어요"·읽기 전용·상대 초대 안내·답할 일 로딩/실패는 그리지 않아요(각각 상단 고정 슬롯·확인 카드에서 보여요)
const QUIET = [
  "새로 답할 일이 없어요",
  "읽기 전용",
  "상대를 초대해",
  "불러오는 중",
  "불러오지 못했어요",
]
function NextStepCard({ p }: { p: HomeDashboardProps }) {
  if (!p.rooms.length) return null
  const text = p.nextStep(p.room)
  if (QUIET.some((q) => text.includes(q))) return null
  const act = p.readOnly ? undefined : p.nextAction?.(p.room)
  return (
    <section
      aria-label="다음 할 일"
      className="flex min-w-0 items-center gap-3 rounded-[14px] bg-white p-4 shadow-[inset_0_0_0_1px_var(--color-line)]"
    >
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <small className="text-[13px] font-bold text-sub">다음 할 일</small>
        <strong className="text-[15px] text-ink [overflow-wrap:anywhere]">
          {text}
        </strong>
      </span>
      {act && (
        <Button variant="outline" className="flex-none" onClick={act.onClick}>
          {act.label}
          <ChevronRight aria-hidden />
        </Button>
      )}
    </section>
  )
}

function RoomSection({
  p,
  id,
  className,
}: {
  p: HomeDashboardProps
  id: string
  className: string
}) {
  const { room, rooms } = p
  return (
    <section
      aria-labelledby={id}
      className={cn(
        "flex min-w-0 flex-col gap-2 rounded-[14px] bg-white p-4",
        className,
      )}
    >
      {!rooms.length ? (
        <EmptyState
          title="첫 호실 기록을 만들어 보세요"
          action={
            <Button onClick={p.onNewRoom}>
              <Plus />새 호실 만들기
            </Button>
          }
        />
      ) : (
        <>
          <div className="flex items-baseline justify-between gap-3">
            <h2 id={id} className="m-0 text-[15px] font-extrabold text-ink">
              {room.name}
            </h2>
            {rooms.length > 1 && (
              <Button
                variant="link"
                className={linkBtn}
                onClick={() => p.onGo("rooms")}
              >
                다른 호실 {rooms.length - 1}곳
              </Button>
            )}
          </div>
          {room.address && (
            <p className="m-0 text-[13px] text-sub">{room.address}</p>
          )}
          <p className="m-0 text-[13px] text-sub">
            {statusText(room.status)} · {statusText(connectionText(room))}
          </p>
          <p className="m-0 text-sm font-bold text-brand">
            다음 할 일: {p.nextStep(room)}
          </p>
          <div className="mt-1 flex gap-2">
            <Button
              variant="outline"
              className="flex-1"
              onClick={() => p.onGo("inspection")}
            >
              점검 · 정산
            </Button>
            <Button
              variant="outline"
              className="flex-1"
              onClick={() => p.onGo("connection")}
            >
              상대 연결
            </Button>
          </div>
        </>
      )}
    </section>
  )
}
