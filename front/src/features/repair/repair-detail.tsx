import { useState, type ReactNode } from "react"
import {
  ArrowLeft,
  Camera,
  ChevronRight,
  EyeOff,
  History,
  Link2,
  Pencil,
  Plus,
  Share2,
  User,
  Users,
} from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card, CardContent } from "@/components/ui/card"
import { CountChip, Fold } from "@/components/common/fold"
import { type Event, type Repair, type Role, type Room } from "@/data/demo"
import { StatusTag, TurnBadge } from "@/components/common/home-dashboard"
import { Stamp } from "@/components/common/stamp"
import { repairSummary } from "@/features/repair/repair-summary"
import { cn } from "cn"
import { moneyLabel } from "@/lib/activity"
import { myTurn } from "@/lib/turn"
import { isAlone, roomSoloReason, soloReasonText } from "@/lib/repair-rules"
import { other } from "@/data/demo"
import { READY } from "@/api/connected"
import { NotReady } from "@/components/common/not-ready"
import { SentLine } from "@/components/common/sent-line"
import { SupplementNotes } from "@/components/common/supplement-notes"
import { ackText, sideName } from "@/lib/words"
import { repairWord, statusText, type StatusTone } from "@/lib/plain-words"

export type DetailTab = "record" | "money" | "progress" | "timeline"

// 하자 줄의 상태 표시(문구는 공통 ackText, 08-화면-기본-틀 1장). 기다림·보충 요청은 노랑(아직 안 끝남),
// 이견·확인 없음은 색 없이 글로만 보여요
const ackTone: Record<Repair["ack"], StatusTone> = {
  확인됨: "done",
  "확인 대기": "wait",
  "보충 요청": "wait",
  이견: "progress",
  "상대 미확인": "progress",
}
const REPAIR_STEPS: Repair["status"][] = [
  "확인 전",
  "확인 완료",
  "처리 중",
  "처리 완료",
]
// 진행 단계의 화면 말(서버 값은 그대로)
const STEP_WORD: Record<Repair["status"], string> = {
  "확인 전": "하자 확인 전",
  "확인 완료": "하자 확인",
  "처리 중": "고치는 중",
  "처리 완료": "수리 끝",
}
const moneyTone = (r: Repair): StatusTone => {
  const m = moneyLabel(r)
  // 정하기 전·답 기다림은 노랑, 이견은 색 없이
  return m === "합의됨" || m === "비용 없음"
    ? "done"
    : m === "이견"
      ? "progress"
      : "wait"
}
const repairTone = (s: Repair["status"]): StatusTone =>
  s === "처리 완료" ? "done" : "progress"

export interface RepairDetailProps {
  r: Repair
  room: Room
  role: Role
  events: Event[]
  isGuest?: boolean
  activeTab?: DetailTab
  onTabChange?: (tab: DetailTab) => void
  progressCount?: number
  onBack: () => void
  backLabel: string
  gallery: ReactNode
  description: ReactNode
  actions?: ReactNode
  corrections: ReactNode
  timeline: ReactNode
  money?: ReactNode
  payments?: ReactNode
  causes?: ReactNode
  progress?: ReactNode
  sameZone?: ReactNode
  notices?: ReactNode
  extra?: ReactNode
  photoSettings?: ReactNode
  onEdit?: () => void
  onAddPhotos?: () => void
  onNewRepair?: () => void
  onShare?: () => void
  onCopyLink?: () => void
}

const isMoneyTurn = (turn?: string) =>
  turn === "비용 제안 응답" ||
  turn === "바꾸자는 안 응답" ||
  turn === "지불 금액 확인"

const card =
  "min-w-0 gap-3.5 rounded-[18px] border border-line bg-white py-5 shadow-[0_1px_2px_#1f2a330a] ring-0"

// 혼자 기록 중(상대 없음)은 맨 위 '혼자 기록하고 있어요'와 겹쳐 생략하고, 같이 확인 중이거나 특수 단독 사유(탈퇴·공유 중단)만 보여요.
function ModeBadge({ room, role }: { room: Room; role: Role }) {
  const solo = roomSoloReason(room)
  if (solo === "상대 없음") return null
  const base =
    "inline-flex h-6 items-center gap-1 rounded-full px-2.5 text-xs font-bold"
  if (!solo)
    return (
      <span className={cn(base, "bg-brand text-white")}>
        <Users size={13} aria-hidden />
        {sideName(other(role))}
        {sideName(other(role)).endsWith("자") ? "와" : "과"} 같이 확인 중
      </span>
    )
  return (
    <span
      className={cn(
        base,
        "border border-dashed border-line-strong bg-white text-sub",
      )}
      title={soloReasonText[solo]}
    >
      <User size={13} aria-hidden />
      {`혼자 진행 중 · ${solo}`}
    </span>
  )
}

// 수리 건 상세(S-12):
// - 상단 고정: 제목·빠른 도구 → 하자/수리/수리비 세 줄 요약(08 1장) → 지금 할 일(상태 안내·고친 내용·주 행동 버튼)
// - 하단 탭(회원): [사진 · 내용] [수리비 · 지불] [진행 · 원인] [경과]로 분리해 한 화면에 쏟아지지 않게 정리
// - 사진 추가·사진 가리기/관리는 케밥 메뉴를 거치지 않고 사진 영역 바로 위 도구 바에서 1클릭으로 열어요
export function RepairDetail(p: RepairDetailProps) {
  const { r, role, room, events } = p
  const [internalTab, setInternalTab] = useState<DetailTab>("record")
  const tab = p.activeTab ?? internalTab
  const setTab = p.onTabChange ?? setInternalTab
  const [showPhotos, setShowPhotos] = useState(false)

  const s = repairSummary(r, role, room, events)
  const turn = p.isGuest ? undefined : myTurn(r, role)
  const moneyTurn = isMoneyTurn(turn)
  const step =
    r.status === "처리 완료"
      ? REPAIR_STEPS.length
      : REPAIR_STEPS.indexOf(r.status)
  const row = "flex items-start gap-2.5 py-2 first:pt-0 last:pb-0"
  const rowLabel = "w-10 flex-none pt-0.5 text-xs font-bold text-sub"

  const tabs: {
    id: DetailTab
    label: string
    count?: number
    dot?: boolean
  }[] = [
    { id: "record", label: "사진 · 내용" },
    ...(p.money || p.payments
      ? [{ id: "money" as const, label: "수리비 · 지불", dot: moneyTurn }]
      : []),
    ...(p.progress || p.causes
      ? [
          {
            id: "progress" as const,
            label: "진행 · 원인",
            count: p.progressCount,
          },
        ]
      : []),
    { id: "timeline", label: "경과", count: events.length },
  ]

  return (
    <div className="flex flex-col gap-4">
      {!p.isGuest && (
        <Button
          variant="link"
          className="self-start text-[15px] text-brand"
          onClick={p.onBack}
        >
          <ArrowLeft />
          {p.backLabel}
        </Button>
      )}
      <header className="relative flex flex-col gap-2">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="flex min-w-0 flex-1 flex-col items-start gap-1.5">
            <div className="flex flex-wrap items-center gap-1.5">
              {turn && <TurnBadge>내 차례 · {turn}</TurnBadge>}
              {!p.isGuest && <ModeBadge room={room} role={role} />}
            </div>
            <h1 className="text-[26px] leading-[1.3] font-extrabold tracking-[-.5px] text-ink [overflow-wrap:anywhere] md:text-3xl">
              {r.title}
            </h1>
            <p className="text-[15px] text-sub">
              {r.zone.replace(" · ", " › ")} · {r.date} {sideName(r.author)}{" "}
              등록
              {r.recurrenceOf ? " · 이전 수리 건 이후 재발" : ""}
            </p>
          </div>
          {!p.isGuest && (
            <div className="flex flex-wrap items-center gap-2">
              {p.onEdit && (
                <Button variant="outline" size="sm" onClick={p.onEdit}>
                  <Pencil />
                  고치기
                </Button>
              )}
              {p.onShare && (
                <Button variant="outline" size="sm" onClick={p.onShare}>
                  <Share2 />
                  상대 초대하기
                </Button>
              )}
              {p.onCopyLink && (
                <Button variant="outline" size="sm" onClick={p.onCopyLink}>
                  <Link2 />
                  공유 링크 복사
                </Button>
              )}
              {p.onNewRepair && (
                <Button variant="outline" size="sm" onClick={p.onNewRepair}>
                  <Plus />
                  하자 등록
                </Button>
              )}
            </div>
          )}
        </div>
      </header>

      {/* 상단 요약: PC에서는 왼쪽 '지금 할 일' + 오른쪽 컴팩트 '상태 요약(하자·수리·수리비)' 2열로 배치해 세로 높이를 줄여요 */}
      {(() => {
        const statusSummary = (
          <section
            aria-label="상태 요약"
            className="divide-y divide-line rounded-[16px] border border-line bg-white px-4 py-3 shadow-[0_1px_2px_#1f2a330a]"
          >
            {!(isAlone(room) && r.ack === "확인 대기") && (
              <div className={row}>
                <span className={rowLabel}>하자</span>
                <div className="flex min-w-0 flex-1 flex-wrap gap-1">
                  <StatusTag raw tone={ackTone[r.ack]}>
                    {r.ack === "상대 미확인"
                      ? `${ackText(r.ack)} · 72시간 경과`
                      : ackText(r.ack)}
                  </StatusTag>
                  <SentLine
                    kind="DEFECT_CONFIRM"
                    target={{ kind: "REPAIR_CASE", id: r.id }}
                    className="basis-full"
                  />
                  {r.supplements?.length ? (
                    <div className="basis-full">
                      <SupplementNotes notes={r.supplements} by={r.author} />
                    </div>
                  ) : null}
                </div>
                {r.ack === "확인됨" && <Stamp seed={r.id} size={30} />}
              </div>
            )}
            <div className={row}>
              <span className={rowLabel}>수리</span>
              <div className="flex min-w-0 flex-1 flex-col gap-1.5">
                <div className="flex flex-wrap items-center gap-1">
                  <StatusTag raw tone={repairTone(r.status)}>
                    {repairWord(r.status)}
                  </StatusTag>
                  {r.startFlag && (
                    <StatusTag raw tone="progress">
                      {r.startFlag}
                    </StatusTag>
                  )}
                </div>
                <ol
                  className="m-0 flex list-none gap-1 p-0"
                  aria-label={`수리 진행 단계 · ${STEP_WORD[r.status]}`}
                >
                  {REPAIR_STEPS.map((x, i) => (
                    <li
                      key={x}
                      className="flex min-w-0 flex-1 flex-col gap-0.5"
                    >
                      <span
                        className={cn(
                          "h-1 rounded-full",
                          i <= step ? "bg-brand" : "bg-chip",
                        )}
                        aria-hidden
                      />
                      <span
                        className={cn(
                          "truncate text-[11px]",
                          i === step
                            ? "font-bold text-brand"
                            : i < step
                              ? "text-ink"
                              : "text-faint",
                        )}
                      >
                        {STEP_WORD[x]}
                      </span>
                    </li>
                  ))}
                </ol>
                <SentLine
                  kind="CLOSE_CONFIRM"
                  target={{ kind: "REPAIR_CASE", id: r.id }}
                />
              </div>
            </div>
            {!p.isGuest && (
              <div className={row}>
                <span className={rowLabel}>수리비</span>
                <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-x-2 gap-y-1">
                  <StatusTag raw tone={moneyTone(r)}>
                    {statusText(moneyLabel(r))}
                  </StatusTag>
                  <Button
                    variant="link"
                    size="sm"
                    className="h-auto min-h-0 p-0 text-xs font-bold"
                    onClick={() => setTab("money")}
                  >
                    수리비 보기
                    <ChevronRight size={13} aria-hidden />
                  </Button>
                </div>
              </div>
            )}
          </section>
        )
        if (p.isGuest) return statusSummary
        return (
          <div className="grid grid-cols-1 items-start gap-4 lg:grid-cols-[minmax(0,1fr)_310px]">
            <Card className="min-w-0 gap-3 rounded-[16px] border border-line bg-white py-4 shadow-[0_1px_2px_#1f2a330a] ring-0">
              <CardContent className="space-y-3.5 px-4 md:px-5">
                <div
                  className="rounded-[12px] bg-soft px-3.5 py-3"
                  role="status"
                >
                  <strong className="block text-[15px] text-ink">
                    {s.title}
                  </strong>
                  <p className="mt-1 text-sm leading-[1.6] text-sub">
                    {s.body}
                  </p>
                </div>
                {p.corrections}
                {p.actions && (
                  <div className="max-sm:[&_.actions>[data-slot=button]]:flex-1">
                    {p.actions}
                  </div>
                )}
              </CardContent>
            </Card>
            {statusSummary}
          </div>
        )
      })()}

      {p.notices}

      {/* 게스트 링크 열람: 탭 없이 사진·설명·경과만 간결하게 표시 */}
      {p.isGuest ? (
        <>
          <Card className={card}>
            <CardContent className="space-y-4 px-5 max-md:px-4">
              {p.gallery}
              {p.description}
              {p.corrections}
            </CardContent>
          </Card>
          <Fold
            title="경과"
            count={events.length}
            icon={<History size={16} />}
            className="mt-0 rounded-[18px] shadow-[0_1px_2px_#1f2a330a]"
          >
            {p.timeline}
          </Fold>
        </>
      ) : (
        <>
          {/* 섹션 탭: 사진·내용 / 수리비·지불 / 진행·원인 / 경과 (균일 너비) */}
          <div
            role="tablist"
            aria-label="하자 상세 항목"
            className="inline-grid max-w-full auto-cols-fr grid-flow-col gap-1 overflow-x-auto rounded-[12px] border border-line bg-white p-1 shadow-[0_1px_2px_#1f2a3308] [scrollbar-width:none] max-md:grid max-md:w-full [&::-webkit-scrollbar]:hidden"
          >
            {tabs.map((t) => {
              const active = tab === t.id
              return (
                <button
                  key={t.id}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  onClick={() => setTab(t.id)}
                  className={cn(
                    "inline-flex min-h-9 min-w-[104px] items-center justify-center gap-1.5 rounded-[9px] px-3 text-sm font-semibold whitespace-nowrap transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand max-md:min-w-0",
                    active
                      ? "bg-brand text-white shadow-[0_1px_2px_#1f2a3318]"
                      : "text-sub hover:bg-hover hover:text-ink",
                  )}
                >
                  {t.dot && (
                    <span
                      className={cn(
                        "size-2 rounded-full",
                        active ? "bg-turn-line" : "bg-turn",
                      )}
                      aria-hidden
                    />
                  )}
                  {t.label}
                  {t.count !== undefined && t.count > 0 && (
                    <CountChip
                      className={active ? "bg-white/20 text-white" : undefined}
                    >
                      {t.count}
                    </CountChip>
                  )}
                </button>
              )
            })}
          </div>

          {tab === "record" && (
            <div className="flex flex-col gap-4">
              <Card className={card}>
                <CardContent className="space-y-4 px-5 max-md:px-4">
                  {/* 사진 도구 바: 사진 추가 · 사진 가리기/관리를 케밥 밖으로 꺼내 한눈에 */}
                  {(p.onAddPhotos || p.photoSettings) && (
                    <div className="flex flex-wrap items-center justify-between gap-2 border-b border-line pb-3">
                      <span className="text-sm font-bold text-sub">
                        사진 관리
                      </span>
                      <div className="flex flex-wrap items-center gap-2">
                        {p.onAddPhotos && (
                          <Button
                            size="sm"
                            variant="outline"
                            onClick={p.onAddPhotos}
                          >
                            <Camera />
                            사진 추가
                          </Button>
                        )}
                        {p.photoSettings && (
                          <Button
                            size="sm"
                            variant={showPhotos ? "default" : "outline"}
                            aria-expanded={showPhotos}
                            onClick={() => setShowPhotos((v) => !v)}
                          >
                            <EyeOff />
                            {showPhotos ? "사진 관리 닫기" : "사진 관리"}
                          </Button>
                        )}
                      </div>
                    </div>
                  )}
                  {showPhotos && p.photoSettings}
                  {p.gallery}
                  {p.description}
                </CardContent>
              </Card>
              {p.sameZone}
            </div>
          )}

          {tab === "money" && (p.money || p.payments) && (
            <div className="flex flex-col gap-4">
              <div
                id="repair-money"
                className={cn(
                  "scroll-mt-4",
                  moneyTurn &&
                    "rounded-[18px] ring-2 ring-turn-line ring-offset-2 ring-offset-page",
                )}
              >
                <Card className={card}>
                  <CardContent className="space-y-5 px-5 max-md:px-4">
                    <div className="flex flex-wrap items-center gap-2">
                      <h2 className="text-lg font-extrabold text-ink">
                        수리비
                      </h2>
                      <StatusTag raw tone={moneyTone(r)}>
                        {statusText(moneyLabel(r))}
                      </StatusTag>
                      <small className="basis-full text-[13px] text-sub">
                        수리 진행과 따로 정해요. 낸 돈을 남기고, 누가 얼마나
                        낼지 나눠요.
                      </small>
                    </div>
                    <NotReady
                      ready={READY.payments()}
                      note="지불 기록 남기기·확인은 아직 준비 중이에요."
                    >
                      {p.payments}
                    </NotReady>
                    {p.money && p.payments && (
                      <hr className="border-line" aria-hidden />
                    )}
                    <NotReady
                      ready={READY.proposals()}
                      note="수리비 나누기 제안은 아직 준비 중이에요."
                    >
                      {p.money}
                    </NotReady>
                  </CardContent>
                </Card>
              </div>
              {p.extra}
            </div>
          )}

          {tab === "progress" && (
            <div className="flex flex-col gap-4">
              {p.progress}
              {p.causes}
            </div>
          )}

          {tab === "timeline" && (
            <Card className={card}>
              <CardContent className="px-5 max-md:px-4">
                <div className="mb-3 flex items-center gap-2">
                  <History size={18} className="text-brand" aria-hidden />
                  <h2 className="text-lg font-extrabold text-ink">경과</h2>
                  <CountChip>{events.length}</CountChip>
                </div>
                {p.timeline}
              </CardContent>
            </Card>
          )}
        </>
      )}
    </div>
  )
}
