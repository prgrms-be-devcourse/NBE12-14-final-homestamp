import { useState, type ReactNode } from "react"
import {
  ArrowLeft,
  Camera,
  ChevronRight,
  EyeOff,
  History,
  Pencil,
} from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card, CardContent } from "@/components/ui/card"
import { Fold } from "@/components/common/fold"
import { type Event, type Repair, type Role, type Room } from "@/data/demo"
import { StatusTag, TurnBadge } from "@/components/common/home-dashboard"
import { Stamp } from "@/components/common/stamp"
import { repairSummary } from "@/features/repair/repair-summary"
import { cn } from "cn"
import { moneyLabel } from "@/lib/activity"
import { nextForMe } from "@/lib/repair-stage"
import { isAlone } from "@/lib/repair-rules"
import { READY } from "@/api/connected"
import { NotReady } from "@/components/common/not-ready"
import { SentLine } from "@/components/common/sent-line"
import { isOtherSoloReason, soloReasonLabel } from "@/lib/solo-reason"
import { SupplementNotes } from "@/components/common/supplement-notes"
import { ackText, sideName } from "@/lib/words"
import { currentReasons, type CurrentReason } from "@/lib/current-reasons"
import { repairWord, statusText, type StatusTone } from "@/lib/plain-words"

import type { DetailTab } from "@/lib/repair-rules"

export type { DetailTab }

// 하자 줄의 상태 표시(문구는 공통 ackText, 08-화면-기본-틀 1장). 기다림·보충 요청은 노랑(아직 안 끝남),
// 이견·확인 없음은 색 없이 글로만 보여요
const ackTone: Record<Repair["ack"], StatusTone> = {
  확인됨: "done",
  "확인 대기": "wait",
  "보충 요청": "wait",
  이견: "progress",
  "상대 미확인": "progress",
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
  readOnly?: boolean
  activeTab?: DetailTab
  onTabChange?: (tab: DetailTab) => void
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
  photoSettings?: ReactNode
  onEdit?: () => void
  onAddPhotos?: () => void
  onReplyProgress?: () => void
  onNewRepair?: () => void
}

const isMoneyTurn = (turn?: string) =>
  turn === "비용 제안 응답" ||
  turn === "바꾸자는 안 응답" ||
  turn === "지불 금액 확인"

const card =
  "min-w-0 gap-4 rounded-2xl border border-line bg-white py-5 shadow-none ring-0"

// 수리 건 상세(S-12):
// - 하자·수리·수리비 상태와 내 응답·실행할 수 있는 버튼은 상단에 모아요(08 1장).
// - 경과는 진행·이력에서 펼쳐 보고 사진과 수리비는 각 탭에서 확인해요.
// - 사진 추가·사진 가리기/관리는 케밥 메뉴를 거치지 않고 사진 영역 바로 위 도구 바에서 1클릭으로 열어요
export function RepairDetail(p: RepairDetailProps) {
  const { r, role, room, events } = p
  const [internalTab, setInternalTab] = useState<DetailTab>("record")
  const tab = p.activeTab ?? internalTab
  const setTab = p.onTabChange ?? setInternalTab
  const [showPhotos, setShowPhotos] = useState(false)
  // 하자 확인 미확인의 이유(서버가 미확인 때 정함, 양쪽 같은 값, #868). 연결 전이었으면 "72시간"이 아니라 "당시 연결 전이었어요"예요(03 1-4)
  const defectReason = r.ackSoloReason

  const s = repairSummary(r, role, room, events)
  // 지금 걸린 상대의 사유를 그 상태 줄 바로 아래에 둬요(상태와 사유를 한 자리에, 06 S-12). 링크 손님에게는 보이지 않아요
  const reasons = p.isGuest ? {} : currentReasons(r, events)
  const turn = p.isGuest || p.readOnly ? undefined : nextForMe(r, role)
  const moneyTurn = isMoneyTurn(turn)
  const progressTurn = turn === "진행 상황 답하기" || turn === "바뀐 상황 확인"
  const turnTab = moneyTurn ? "money" : progressTurn ? "progress" : undefined
  const openTurn = turnTab
    ? turn === "진행 상황 답하기" && p.onReplyProgress
      ? p.onReplyProgress
      : () => setTab(turnTab)
    : undefined
  const row = "flex items-start gap-3 py-2.5 first:pt-0 last:pb-0"
  const rowLabel = "w-12 flex-none pt-0.5 text-xs font-bold text-sub"

  const tabs: { id: DetailTab; label: string; dot?: boolean }[] = [
    { id: "record", label: "하자 기록" },
    ...(p.money || p.payments
      ? [{ id: "money" as const, label: "수리비", dot: moneyTurn }]
      : []),
    { id: "progress", label: "진행·이력", dot: progressTurn },
  ]
  // 알림에서 연 탭(수리비 등)이 이 건에 없으면 하자 기록으로 보여요
  const shownTab = tabs.some((t) => t.id === tab) ? tab : "record"

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-1.5">
        {!p.isGuest && (
          <Button
            variant="link"
            className="h-auto min-h-9 self-start px-0 py-1 text-[15px] text-brand"
            onClick={p.onBack}
          >
            <ArrowLeft size={16} aria-hidden />
            {p.backLabel}
          </Button>
        )}
        <header className="relative flex flex-col gap-2">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div className="flex min-w-0 flex-1 flex-col items-start gap-1.5">
              <h1 className="text-[26px] leading-[1.3] font-extrabold tracking-[-0.02em] text-ink [overflow-wrap:anywhere] md:text-3xl">
                {r.title}
              </h1>
              <p className="text-[15px] text-sub">
                {r.zone.replace(" · ", " › ")} · {r.date} {sideName(r.author)}{" "}
                등록
                {r.recurrenceOf ? " · 이전 수리 건 이후 재발" : ""}
              </p>
            </div>
            {!p.isGuest && p.onEdit && (
              <div className="flex flex-wrap items-center gap-2">
                <Button variant="outline" size="sm" onClick={p.onEdit}>
                  <Pencil size={15} aria-hidden />
                  고치기
                </Button>
              </div>
            )}
          </div>
        </header>
      </div>

      <section className="grid overflow-hidden rounded-2xl border border-line bg-white lg:[&:has(>div:nth-child(2):not(:empty))]:grid-cols-[minmax(0,1fr)_minmax(0,1.15fr)]">
        <div
          aria-label="현재 상태"
          className="divide-y divide-line p-5 max-md:p-4"
        >
          {!(isAlone(room) && r.ack === "확인 대기") && (
            <div className={row}>
              <span className={rowLabel}>하자</span>
              <div className="flex min-w-0 flex-1 flex-wrap gap-1">
                <StatusTag raw tone={ackTone[r.ack]}>
                  {r.ack === "상대 미확인"
                    ? isOtherSoloReason(defectReason)
                      ? `${ackText(r.ack)} · ${soloReasonLabel(defectReason)}`
                      : `${ackText(r.ack)} · 72시간 경과`
                    : ackText(r.ack)}
                </StatusTag>
                {reasons.defect && (
                  <ReasonLine
                    label={r.ack === "이견" ? "이견 사유" : "더 필요한 것"}
                    reason={reasons.defect}
                  />
                )}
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
                <StatusTag raw tone={r.closeBy ? "wait" : repairTone(r.status)}>
                  {!p.isGuest && (r.closeBy || r.status === "처리 완료")
                    ? s.title
                    : repairWord(r.status)}
                </StatusTag>
                {r.startFlag && (
                  <StatusTag raw tone="progress">
                    {r.startFlag}
                  </StatusTag>
                )}
              </div>
              {!p.isGuest && (r.closeUnconfirmed || r.soloClosed) && s.body && (
                <p className="m-0 text-sm text-sub">{s.body}</p>
              )}
              {reasons.notYet && (
                <ReasonLine label="아직 안 됐어요" reason={reasons.notYet} />
              )}
              <SentLine
                kind="CLOSE_CONFIRM"
                target={{ kind: "REPAIR_CASE", id: r.id }}
              />
            </div>
          </div>
          {!p.isGuest && (
            <div className={row}>
              <span className={rowLabel}>수리비</span>
              <div className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
                <StatusTag raw tone={moneyTone(r)}>
                  {statusText(moneyLabel(r))}
                </StatusTag>
              </div>
            </div>
          )}
        </div>
        {!p.isGuest && (
          <div
            className={cn(
              "space-y-3 border-t border-line p-5 empty:hidden max-md:p-4 lg:border-t-0 lg:border-l",
              turn ? "bg-turn-bg/55" : "bg-soft/55",
            )}
          >
            {turn &&
              (openTurn ? (
                <Button size="sm" variant="outline" onClick={openTurn}>
                  <TurnBadge>내 차례</TurnBadge> {turn}
                  <ChevronRight size={15} aria-hidden />
                </Button>
              ) : (
                <TurnBadge>{`내 차례 · ${turn}`}</TurnBadge>
              ))}
            {p.corrections}
            {p.actions}
          </div>
        )}
      </section>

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
            className="mt-0 rounded-2xl"
          >
            {p.timeline}
          </Fold>
        </>
      ) : (
        <div className="flex flex-col gap-3">
          {/* 섹션 탭: 사진·내용 / 수리비·지불 / 진행·원인 / 경과 (균일 너비) */}
          <div
            role="tablist"
            aria-label="하자 상세 항목"
            className="inline-grid max-w-full auto-cols-fr grid-flow-col gap-1 overflow-x-auto self-start rounded-xl border border-line bg-white p-1 [scrollbar-width:none] max-md:grid max-md:w-full [&::-webkit-scrollbar]:hidden"
          >
            {tabs.map((t) => {
              const active = shownTab === t.id
              return (
                <button
                  key={t.id}
                  id={`repair-tab-${t.id}`}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  aria-controls={`repair-panel-${t.id}`}
                  onClick={() => setTab(t.id)}
                  className={cn(
                    "inline-flex min-h-10 min-w-[104px] items-center justify-center gap-1.5 rounded-[9px] px-3 text-sm font-semibold whitespace-nowrap transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand max-md:min-w-0",
                    active
                      ? "bg-brand text-white"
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
                </button>
              )
            })}
          </div>

          {shownTab === "record" && (
            <div
              id="repair-panel-record"
              role="tabpanel"
              aria-labelledby="repair-tab-record"
              className="flex flex-col gap-4"
            >
              <Card className={card}>
                <CardContent className="space-y-4 px-5 max-md:px-4">
                  {/* 사진 도구 바: 사진 추가 · 사진 가리기/관리를 케밥 밖으로 꺼내 한눈에 */}
                  {(p.onAddPhotos || p.photoSettings) && (
                    <div className="flex flex-wrap items-center justify-end gap-2 border-b border-line pb-3 max-md:justify-start">
                      {p.onAddPhotos && (
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={p.onAddPhotos}
                        >
                          <Camera size={15} aria-hidden />
                          {r.status === "처리 중"
                            ? "수리 후 사진 추가"
                            : "사진 추가"}
                        </Button>
                      )}
                      {p.photoSettings && (
                        <Button
                          size="sm"
                          variant="outline"
                          className={
                            showPhotos
                              ? "border-brand bg-brand-soft text-brand"
                              : undefined
                          }
                          aria-expanded={showPhotos}
                          onClick={() => setShowPhotos((v) => !v)}
                        >
                          <EyeOff size={15} aria-hidden />
                          {showPhotos ? "사진 관리 닫기" : "사진 관리"}
                        </Button>
                      )}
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

          {shownTab === "money" && (p.money || p.payments) && (
            <div
              id="repair-panel-money"
              role="tabpanel"
              aria-labelledby="repair-tab-money"
            >
              <div id="repair-money" className="scroll-mt-4">
                <Card className={cn(card, moneyTurn && "border-turn-line")}>
                  <CardContent className="space-y-5 px-5 max-md:px-4">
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
            </div>
          )}

          {shownTab === "progress" && (
            <div
              id="repair-panel-progress"
              role="tabpanel"
              aria-labelledby="repair-tab-progress"
              className="flex flex-col gap-4"
            >
              {(p.progress || p.causes) && (
                <Card className={card}>
                  <CardContent className="space-y-4 px-5 max-md:px-4">
                    {p.progress}
                    {p.progress && p.causes && <hr className="border-line" />}
                    {p.causes}
                  </CardContent>
                </Card>
              )}
              <Fold
                title="변경 이력"
                count={events.length}
                icon={<History size={16} />}
                className="mt-0 rounded-2xl"
              >
                {p.timeline}
              </Fold>
            </div>
          )}
        </div>
      )}
    </div>
  )
}

// 상태 줄 아래의 지금 사유 한 줄: 누가 · 무엇을 · 사유
function ReasonLine({
  label,
  reason,
}: {
  label: string
  reason: CurrentReason
}) {
  return (
    <p className="m-0 basis-full rounded-lg bg-soft px-3 py-2 text-sm text-ink [overflow-wrap:anywhere]">
      <span className="font-semibold">
        {sideName(reason.by)} · {label}
      </span>
      <span className="mt-0.5 block">{reason.reason}</span>
    </p>
  )
}
