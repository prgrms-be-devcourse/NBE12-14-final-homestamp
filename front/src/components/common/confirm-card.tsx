import type { Notice } from "@/data/demo"
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react"
import { Check, ChevronRight } from "lucide-react"
import { Button } from "@/components/ui/button"
import { HomeActionRow } from "@/components/common/home-action-row"
import { ErrorState, LoadingState } from "@/components/common/states"
import { Textarea } from "@/components/ui/textarea"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import type {
  Answer,
  AnswerCard,
  AnswerChoice,
  SendResult,
  HomeStaleRepair,
} from "@/api/answers"
import {
  answerLabel,
  firstText,
  hoursLeft,
  cardOrder,
  failureText,
  needsReason,
  splitColumns,
  summaryCounts,
} from "@/lib/answer-cards"
import { clearDraft, loadDraft, saveDraft } from "@/lib/answer-draft"
import { useApi } from "@/api/hooks"
import { errorMessage } from "@/api/errors"
import { markShownInChunks } from "@/api/requests-shown"
import { hasResidentId, RESIDENT_ID_MESSAGE } from "@/lib/service-rules"

// 확인 카드(03 1-4 "확인 카드", 08 12장, 06 NOTI-7): 홈 맨 위에서 내가 답할 것을 두 칸으로 보여 주고,
// [확인 시작]으로 한 건씩 넘기며 고른 뒤 마지막 요약에서 한 번에 보내요.
// 지킬 것: 보내기 전에는 답이 아니에요(자동으로 보내지 않음), 여러 기록을 한꺼번에 맞다고 하는 버튼은 없어요,
// 고른 것은 그 기기에만 24시간 남겨요(lib/answer-draft).

interface Props {
  accountId: string
  cards: readonly AnswerCard[]
  // 서버에 "내가 답할 것"이 아직 없으면 거짓(HTTP 연결 전)
  connected: boolean
  onSend: (choices: readonly AnswerChoice[]) => Promise<SendResult[]>
  // 점검·여러 칸 고친 기록은 그 기록 화면을 열어 골라요
  onOpenRecord: (card: AnswerCard) => void
  readOnly?: boolean
  // 확인 카드 서버 연결 전(connected 거짓)에 대신 보여 줄 응답 필요 알림(#507). 보여 주는 것은 읽음이 아니에요
  responseNotices?: readonly Notice[]
  onOpenNotice?: (n: Notice) => void
  title?: string
  compact?: boolean
  inlineDialog?: boolean
  onCardShown?: (card: AnswerCard) => void
}

type Step = "cards" | "summary" | "result"

// 홈 맨 위 확인 카드: 내가 답할 것을 받아 오고(api.answers), 보낸 뒤와 기록이 바뀔 때 다시 받아요.
// roomId를 주면 그 호실의 확인할 일만 걸러 보여 주고(열람 처리도 화면에 보인 것만), hideWhenEmpty면 비어 있을 때 그리지 않아요.
export function HomeConfirmCard({
  accountId,
  roomId,
  hideWhenEmpty = false,
  compact = false,
  embedded = false,
  title = "확인할 일",
  readOnly,
  onOpenRecord,
  onStale,
  suspended,
  responseNotices,
  onOpenNotice,
  recordName,
}: {
  accountId: string
  roomId?: string
  hideWhenEmpty?: boolean
  compact?: boolean
  embedded?: boolean
  title?: string
  readOnly?: boolean
  onOpenRecord: (card: AnswerCard) => void
  onStale?: (repairs: HomeStaleRepair[]) => void
  suspended?: boolean
  responseNotices?: readonly Notice[]
  onOpenNotice?: (n: Notice) => void
  // 줄 제목 뒤에 붙일 기록 이름(하자 제목 등). 없으면 종류 이름만 보여요(UX 후보 2)
  recordName?: (card: AnswerCard) => string | undefined
}) {
  const api = useApi()
  const [state, setState] =
    useState<Awaited<ReturnType<typeof api.answers.list>>>()
  const [error, setError] = useState("")
  const [tick, setTick] = useState(0)
  const [listOpen, setListOpen] = useState(false)
  const shown = useRef(new Set<string>())
  const retry = () => {
    setError("")
    setTick((t) => t + 1)
  }

  useEffect(() => api.records.subscribe(() => setTick((t) => t + 1)), [api])
  useEffect(() => {
    let alive = true
    api.answers.list({ accountId }).then(
      (result) => {
        if (!alive) return
        setState(result)
        setError("")
        if (result.stale) onStale?.(result.stale)
      },
      (e) => {
        if (alive) setError(errorMessage(e))
      },
    )
    return () => {
      alive = false
    }
  }, [api, accountId, onStale, tick])

  const visibleCards = useMemo(
    () =>
      (!state
        ? []
        : roomId
          ? state.cards.filter((c) => c.roomId === roomId)
          : state.cards
      ).map((c) => {
        const name = recordName?.(c)
        return name ? { ...c, title: `${c.title} · ${name}` } : c
      }),
    [state, roomId, recordName],
  )
  const visibleNotices = useMemo(
    () =>
      roomId
        ? (responseNotices ?? []).filter((n) => n.roomId === roomId)
        : (responseNotices ?? []),
    [responseNotices, roomId],
  )

  const markCardsShown = useCallback(
    (cards: readonly AnswerCard[]) => {
      if (suspended || error || !state?.connected) return
      const byRoom = new Map<string, string[]>()
      for (const { serverRequestId, roomId: cardRoomId } of cards) {
        if (!serverRequestId || shown.current.has(serverRequestId)) continue
        const ids = byRoom.get(cardRoomId) ?? []
        ids.push(serverRequestId)
        byRoom.set(cardRoomId, ids)
        shown.current.add(serverRequestId)
      }
      for (const [cardRoomId, ids] of byRoom)
        void markShownInChunks(api, accountId, cardRoomId, ids)
    },
    [api, accountId, error, state, suspended],
  )
  const recordList =
    visibleCards.length > 0 && visibleCards.every((card) => card.openInRecord)
  const collapsed = embedded || compact
  const urgentHours = useMemo(
    () =>
      visibleCards
        .filter((c) => c.first)
        .map((c) => hoursLeft(c.dueAt))
        .filter((h): h is number => h !== undefined)
        .reduce<number | undefined>(
          (min, h) => (min === undefined || h < min ? h : min),
          undefined,
        ),
    [visibleCards],
  )
  const urgentHint =
    urgentHours !== undefined ? `먼저 볼 것 ${urgentHours}시간 남음` : undefined
  useEffect(() => {
    if (!collapsed || (listOpen && recordList)) markCardsShown(visibleCards)
  }, [collapsed, listOpen, markCardsShown, recordList, visibleCards])
  const openRecord = (card: AnswerCard) => {
    if (embedded) setListOpen(false)
    onOpenRecord(card)
  }

  if (error)
    return (
      <Shell title={title}>
        <ErrorState message={error} onRetry={retry} />
      </Shell>
    )
  if (!state) {
    if (hideWhenEmpty) return null
    return (
      <Shell title={title}>
        <LoadingState label="확인할 일을 불러오는 중이에요" />
      </Shell>
    )
  }

  if (
    hideWhenEmpty &&
    visibleCards.length === 0 &&
    (state.connected || visibleNotices.length === 0)
  )
    return null

  let content: ReactNode
  if (recordList) {
    if (compact && !embedded) {
      const firstCard = visibleCards[0]
      const firstLabel = firstCard.roomName
        ? `${firstCard.roomName} · ${firstCard.title}`
        : firstCard.title
      const summary =
        visibleCards.length === 1
          ? firstLabel
          : `${firstLabel} 외 ${visibleCards.length - 1}건`
      const summaryText = urgentHint ? `${summary} · ${urgentHint}` : summary
      return (
        <>
          <section
            aria-labelledby="home-answer"
            className="flex min-w-0 flex-wrap items-center justify-between gap-3 rounded-[14px] bg-white px-4 py-3 shadow-[inset_0_0_0_1.5px_var(--color-turn)]"
          >
            <div className="flex min-w-0 flex-1 items-center gap-2.5">
              <span className="inline-grid h-7 min-w-7 shrink-0 place-items-center rounded-full bg-turn-badge px-1.5 text-sm font-extrabold text-white tabular-nums">
                {visibleCards.length}
              </span>
              <div className="flex min-w-0 flex-1 flex-wrap items-baseline gap-x-2 gap-y-0.5">
                <h2
                  id="home-answer"
                  className="m-0 shrink-0 text-[15px] font-extrabold text-ink"
                >
                  {title}
                </h2>
                <span className="truncate text-sm text-sub">{summaryText}</span>
              </div>
            </div>
            <Button
              type="button"
              size="sm"
              variant="outline"
              className="min-w-[124px] shrink-0 justify-center"
              onClick={() => {
                if (visibleCards.length === 1) {
                  markCardsShown([firstCard])
                  onOpenRecord(firstCard)
                } else {
                  setListOpen(true)
                }
              }}
            >
              {visibleCards.length === 1 ? "바로 보기" : "목록 보기"}
              <ChevronRight />
            </Button>
          </section>
          {visibleCards.length > 1 && (
            <Dialog open={listOpen} onOpenChange={setListOpen}>
              <DialogContent className="app-dialog">
                <DialogHeader>
                  <DialogTitle>
                    {title} ({visibleCards.length}건)
                  </DialogTitle>
                  <DialogDescription>
                    항목을 고르면 해당 기록 화면으로 바로 이동해요.
                  </DialogDescription>
                </DialogHeader>
                <ul className="m-0 grid list-none gap-2 p-0">
                  {visibleCards.map((card) => (
                    <li key={card.requestId}>
                      <button
                        type="button"
                        className="flex w-full items-center justify-between gap-3 rounded-[12px] border border-line bg-white p-3 text-left hover:bg-hover focus-visible:outline-2 focus-visible:outline-brand"
                        onClick={() => {
                          setListOpen(false)
                          onOpenRecord(card)
                        }}
                      >
                        <span className="grid min-w-0 gap-0.5">
                          <strong className="break-words text-sm text-ink">
                            {card.title}
                          </strong>
                          {card.roomName && (
                            <small className="text-sub">{card.roomName}</small>
                          )}
                          {card.detail && (
                            <small className="text-sub">{card.detail}</small>
                          )}
                        </span>
                        <ChevronRight
                          size={18}
                          className="shrink-0 text-faint"
                          aria-hidden
                        />
                      </button>
                    </li>
                  ))}
                </ul>
              </DialogContent>
            </Dialog>
          )}
        </>
      )
    }
    content = (
      <Shell count={visibleCards.length} title={title}>
        <ul className="m-0 grid list-none gap-2 p-0">
          {visibleCards.map((card) => (
            <li key={card.requestId}>
              <button
                type="button"
                className="flex w-full items-center justify-between gap-3 rounded-[12px] border border-line bg-white p-3 text-left hover:bg-hover focus-visible:outline-2 focus-visible:outline-brand"
                onClick={() => openRecord(card)}
              >
                <span className="grid min-w-0 gap-0.5">
                  <strong className="break-words text-sm text-ink">
                    {card.title}
                  </strong>
                  {card.roomName && (
                    <small className="text-sub">{card.roomName}</small>
                  )}
                  {card.detail && (
                    <small className="text-sub">{card.detail}</small>
                  )}
                </span>
                <ChevronRight
                  size={18}
                  className="shrink-0 text-faint"
                  aria-hidden
                />
              </button>
            </li>
          ))}
        </ul>
      </Shell>
    )
  } else
    content = (
      <ConfirmCard
        accountId={accountId}
        cards={visibleCards}
        connected={state.connected}
        readOnly={readOnly}
        onOpenRecord={openRecord}
        responseNotices={visibleNotices}
        onOpenNotice={onOpenNotice}
        title={title}
        compact={compact && !embedded}
        inlineDialog={embedded}
        onCardShown={collapsed ? (card) => markCardsShown([card]) : undefined}
        onSend={async (choices) => {
          const session = { accountId }
          const results = await api.answers.send(session, visibleCards, choices)
          await api.records.load(session).catch(() => {})
          setTick((t) => t + 1)
          return results
        }}
      />
    )
  if (!embedded) return content
  return (
    <>
      <HomeActionRow
        label={title}
        hint={urgentHint}
        count={state.connected ? visibleCards.length : undefined}
        attention
        opensDialog
        onClick={() => setListOpen(true)}
      />
      <Dialog open={listOpen} onOpenChange={setListOpen}>
        <DialogContent className="app-dialog max-h-[85dvh] overflow-y-auto">
          <DialogHeader className="sr-only">
            <DialogTitle>{title}</DialogTitle>
          </DialogHeader>
          {content}
        </DialogContent>
      </Dialog>
    </>
  )
}

export function ConfirmCard({
  accountId,
  cards,
  connected,
  onSend,
  onOpenRecord,
  readOnly = false,
  responseNotices = [],
  onOpenNotice,
  title = "확인할 일",
  compact = false,
  inlineDialog = false,
  onCardShown,
}: Props) {
  const ordered = useMemo(() => cardOrder(cards), [cards])
  const { first, later } = useMemo(() => splitColumns(cards), [cards])
  const openIds = useMemo(() => new Set(cards.map((c) => c.requestId)), [cards])
  const [choices, setChoices] = useState<Map<string, AnswerChoice>>(
    () => new Map(),
  )
  const [open, setOpen] = useState(false)
  const [step, setStep] = useState<Step>("cards")
  const [index, setIndex] = useState(0)
  const [leaving, setLeaving] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [results, setResults] = useState<SendResult[]>([])
  // 이 기기에 남아 있던 고른 것(돌아왔을 때 "아직 보내지 않은 고른 것 3건")
  const [draft, setDraft] = useState<AnswerChoice[]>([])
  const draftLoaded = useRef(false)

  // 처음 받은 카드로 남아 있던 고른 것을 읽어요. 그사이 답했거나 닫힌 건은 빠져요
  useEffect(() => {
    if (draftLoaded.current || !cards.length) return
    draftLoaded.current = true
    setDraft(loadDraft(accountId, openIds))
  }, [accountId, cards.length, openIds])

  // 고를 때마다 그 기기에 남겨요(탭을 닫아도 돌아오면 이어서)
  const remember = (next: Map<string, AnswerChoice>) => {
    setChoices(next)
    saveDraft(accountId, [...next.values()])
  }

  const chosen = [...choices.values()].filter((c) => openIds.has(c.requestId))
  const counts = summaryCounts(chosen)
  const missingReason = chosen.filter(
    (c) => needsReason(c.answer) && !c.reason?.trim(),
  )
  const current = ordered[index]
  useEffect(() => {
    if (connected && open && step === "cards" && !leaving && current)
      onCardShown?.(current)
  }, [connected, current, leaving, onCardShown, open, step])

  function start(at = 0) {
    setStep("cards")
    setIndex(Math.min(at, Math.max(0, ordered.length - 1)))
    setResults([])
    setError("")
    setOpen(true)
  }
  function resume() {
    const next = new Map(draft.map((c) => [c.requestId, c]))
    setDraft([])
    remember(next)
    setStep("summary")
    setResults([])
    setOpen(true)
  }
  function discardDraft() {
    setDraft([])
    clearDraft(accountId)
  }
  function choose(card: AnswerCard, answer: Answer) {
    const next = new Map(choices)
    const before = next.get(card.requestId)
    // 멱등 키는 그 기록에 처음 고를 때 한 번 정하고 답을 바꿔도 그대로 써요(이미 보낸 적이 있으면 서버가 처음 결과를 돌려줘요)
    next.set(card.requestId, {
      requestId: card.requestId,
      answer,
      reason: needsReason(answer) ? before?.reason : undefined,
      idempotencyKey: before?.idempotencyKey ?? crypto.randomUUID(),
    })
    remember(next)
  }
  function setReason(card: AnswerCard, reason: string) {
    const before = choices.get(card.requestId)
    if (!before) return
    const next = new Map(choices)
    next.set(card.requestId, { ...before, reason })
    remember(next)
  }
  function unchoose(card: AnswerCard) {
    const next = new Map(choices)
    next.delete(card.requestId)
    remember(next)
  }
  function goNext() {
    if (index + 1 < ordered.length) setIndex(index + 1)
    else setStep("summary")
  }
  function close() {
    // 고른 것이 있으면 떠나기 전에 물어요(03 1-4 "카드를 떠나려 하면")
    if (step !== "result" && chosen.length) {
      setLeaving(true)
      return
    }
    setOpen(false)
    setLeaving(false)
  }
  function discardAll() {
    remember(new Map())
    setLeaving(false)
    setOpen(false)
  }
  async function send() {
    if (busy || !chosen.length) return
    if (missingReason.length) {
      setError(
        "사유가 필요한 답이 있어요. 하나씩 다시 보며 사유를 적어 주세요.",
      )
      return
    }
    if (chosen.some((c) => c.reason && hasResidentId(c.reason))) {
      setError(RESIDENT_ID_MESSAGE)
      return
    }
    setBusy(true)
    setError("")
    setLeaving(false)
    let sent: Awaited<ReturnType<typeof onSend>>
    try {
      sent = await onSend(chosen)
    } finally {
      setBusy(false)
    }
    // 보낸 것은 지우고, 보내지 못한 것만 남겨요(다시 보기에서 고칠 수 있게)
    const failed = new Set(sent.filter((r) => !r.ok).map((r) => r.requestId))
    remember(new Map([...choices].filter(([id]) => failed.has(id))))
    setResults(sent)
    setStep("result")
  }

  // 확인 카드 서버 연결 전: 숫자를 세지 않고(0이 "답할 일 없음"으로 읽히지 않게) 응답 필요 알림을 대신 보여요(#507).
  // 여기서 보여 주거나 눌러도 알림 읽음이 아니에요. 읽음(기다림 시작)은 알림 목록에서 알림을 열 때만이에요
  if (!connected)
    return (
      <Shell title={title}>
        <p className="m-0 text-sm text-sub">
          확인 카드는 아직 서버에 연결되지 않았어요. 각 기록 화면에서 답할 수
          있어요.
        </p>
        {responseNotices.length > 0 && (
          <ul className="m-0 flex list-none flex-col gap-2 p-0">
            {responseNotices.map((n) => (
              <li key={n.id} className="flex items-center gap-2">
                <span className="flex-1 text-sm">{n.title}</span>
                {onOpenNotice && (
                  <Button
                    size="sm"
                    variant="outline"
                    aria-label={`${n.title} 기록 보기`}
                    onClick={() => onOpenNotice(n)}
                  >
                    기록 보기
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
      </Shell>
    )

  const dialogTitle =
    step === "cards"
      ? "다 고른 뒤 한 번에 보내요"
      : step === "summary"
        ? "이렇게 보낼게요"
        : "보냈어요"
  const dialogDesc =
    step === "cards" && current
      ? `${index + 1}/${ordered.length} · 보내기 전에는 답이 아니에요`
      : step === "summary"
        ? "[맞아요]는 보낸 뒤 되돌릴 수 없어요. 보내기 전에 다시 볼 수 있어요."
        : "기록마다 따로 처리했어요."
  const dialogBody = leaving ? (
    <div className="flex flex-col gap-3">
      <p className="m-0">고른 {chosen.length}건을 보낼까요?</p>
      <div className="modal-footer">
        <Button variant="outline" onClick={discardAll}>
          버리기
        </Button>
        <Button variant="outline" onClick={() => setLeaving(false)}>
          계속 고르기
        </Button>
        <Button onClick={send} disabled={busy}>
          보내기
        </Button>
      </div>
    </div>
  ) : step === "cards" && current ? (
    <CardStep
      card={current}
      choice={choices.get(current.requestId)}
      onChoose={(a) => choose(current, a)}
      onUnchoose={() => unchoose(current)}
      onReason={(r) => setReason(current, r)}
      onOpenRecord={() => {
        setOpen(false)
        onOpenRecord(current)
      }}
      onNext={goNext}
      onSkip={goNext}
      onSummary={() => setStep("summary")}
    />
  ) : step === "summary" ? (
    <div className="flex flex-col gap-3">
      {chosen.length ? (
        <p className="m-0 text-[15px]">
          맞아요 {counts.ack} · 더 필요해요 {counts.needMore} · 이견{" "}
          {counts.dispute}
        </p>
      ) : (
        <p className="m-0 text-sub">아직 고른 것이 없어요.</p>
      )}
      {missingReason.length > 0 && (
        <p className="m-0 text-sm text-sub">
          사유를 적지 않은 답 {missingReason.length}건
        </p>
      )}
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      <div className="modal-footer">
        <Button variant="outline" onClick={() => start(0)}>
          하나씩 다시 보기
        </Button>
        <Button onClick={send} disabled={busy || !chosen.length}>
          보내기 ({chosen.length}건)
        </Button>
      </div>
    </div>
  ) : (
    <ResultStep
      results={results}
      cards={cards}
      onReview={(id) => {
        const at = ordered.findIndex((c) => c.requestId === id)
        start(at < 0 ? 0 : at)
      }}
      onClose={() => setOpen(false)}
    />
  )

  if (inlineDialog && open) {
    return (
      <div className="flex flex-col gap-4">
        <div className="flex items-start justify-between gap-3">
          <div className="space-y-1">
            <h2 className="m-0 text-lg font-bold text-ink">{dialogTitle}</h2>
            <p className="m-0 text-sm text-sub">{dialogDesc}</p>
          </div>
          <Button type="button" size="sm" variant="ghost" onClick={close}>
            목록으로
          </Button>
        </div>
        {dialogBody}
      </div>
    )
  }

  const dialog = (
    <Dialog open={open} onOpenChange={(v) => (v ? setOpen(true) : close())}>
      <DialogContent className="app-dialog">
        <DialogHeader>
          <DialogTitle>{dialogTitle}</DialogTitle>
          <DialogDescription>{dialogDesc}</DialogDescription>
        </DialogHeader>
        {dialogBody}
      </DialogContent>
    </Dialog>
  )

  if (compact) {
    const summary =
      cards.length === 0
        ? "지금 답할 일이 없어요."
        : [
            first.length > 0 && `먼저 보면 좋아요 ${first.length}건`,
            later.length > 0 && `정산 전까지 보면 돼요 ${later.length}건`,
          ]
            .filter(Boolean)
            .join(" · ")
    return (
      <>
        <section
          aria-labelledby="home-answer"
          className="flex min-w-0 flex-wrap items-center justify-between gap-3 rounded-[14px] bg-white px-4 py-3 shadow-[inset_0_0_0_1.5px_var(--color-turn)]"
        >
          <div className="flex min-w-0 flex-1 items-center gap-2.5">
            <span
              className={
                "inline-grid h-7 min-w-7 shrink-0 place-items-center rounded-full px-1.5 text-sm font-extrabold tabular-nums " +
                (cards.length ? "bg-turn-badge text-white" : "bg-tag text-sub")
              }
            >
              {cards.length}
            </span>
            <div className="flex min-w-0 flex-1 flex-wrap items-baseline gap-x-2 gap-y-0.5">
              <h2
                id="home-answer"
                className="m-0 shrink-0 text-[15px] font-extrabold text-ink"
              >
                {title}
              </h2>
              <span className="truncate text-sm text-sub">{summary}</span>
            </div>
          </div>
          {cards.length > 0 && (
            <div className="flex shrink-0 flex-wrap items-center gap-2">
              {draft.length > 0 && (
                <Button size="sm" variant="outline" onClick={resume}>
                  이어서 보내기 ({draft.length})
                </Button>
              )}
              {!readOnly && (
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  className="min-w-[124px] shrink-0 justify-center"
                  onClick={() => start(0)}
                >
                  확인 시작
                  <ChevronRight />
                </Button>
              )}
            </div>
          )}
        </section>
        {dialog}
      </>
    )
  }

  return (
    <Shell count={cards.length} title={title}>
      {draft.length > 0 && (
        <div className="flex flex-wrap items-center gap-2 rounded-[12px] bg-turn-bg p-3 text-sm">
          <span className="flex-1">
            아직 보내지 않은 고른 것 {draft.length}건이 있어요
          </span>
          <Button size="sm" onClick={resume}>
            이어서 보내기
          </Button>
          <Button size="sm" variant="outline" onClick={discardDraft}>
            버리기
          </Button>
        </div>
      )}
      {cards.length === 0 ? (
        <p className="m-0 text-sm text-sub">
          지금 답할 일이 없어요. 상대가 확인을 요청하면 여기에 먼저 떠요.
        </p>
      ) : (
        <>
          {first.length > 0 && (
            <div className="flex flex-col gap-1">
              <strong className="text-[15px]">
                먼저 보면 좋아요 ({first.length})
              </strong>
              <small className="text-[13px] text-sub">
                {firstText(first[0])}
              </small>
            </div>
          )}
          {later.length > 0 && (
            <strong className="text-[15px]">
              정산 전까지 보면 돼요 ({later.length})
            </strong>
          )}
          {!readOnly && (
            <div className="flex justify-end">
              <Button onClick={() => start(0)}>
                확인 시작
                <ChevronRight />
              </Button>
            </div>
          )}
        </>
      )}
      {dialog}
    </Shell>
  )
}

// count가 없으면(서버 연결 전) 숫자를 보이지 않아요
function Shell({
  count,
  title = "확인할 일",
  children,
}: {
  count?: number
  title?: string
  children: ReactNode
}) {
  return (
    <section
      aria-labelledby="home-answer"
      className="flex min-w-0 flex-col gap-3 rounded-[14px] bg-white p-4 shadow-[inset_0_0_0_1.5px_var(--color-turn)]"
    >
      <div className="flex items-center gap-2.5">
        {count !== undefined && (
          <span
            className={
              "inline-grid h-[34px] min-w-[34px] place-items-center rounded-full px-2 text-[17px] font-extrabold tabular-nums " +
              (count ? "bg-turn-badge text-white" : "bg-tag text-sub")
            }
          >
            {count}
          </span>
        )}
        <h2 id="home-answer" className="m-0 text-lg font-extrabold text-ink">
          {title}
        </h2>
      </div>
      {children}
    </section>
  )
}

function CardStep({
  card,
  choice,
  onChoose,
  onUnchoose,
  onReason,
  onOpenRecord,
  onNext,
  onSkip,
  onSummary,
}: {
  card: AnswerCard
  choice?: AnswerChoice
  onChoose: (a: Answer) => void
  onUnchoose: () => void
  onReason: (r: string) => void
  onOpenRecord: () => void
  onNext: () => void
  onSkip: () => void
  onSummary: () => void
}) {
  const reasonMissing =
    choice && needsReason(choice.answer) && !choice.reason?.trim()
  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-col gap-1 rounded-[12px] p-3 shadow-[inset_0_0_0_1px_var(--color-line)]">
        <strong className="text-[15px] [overflow-wrap:anywhere]">
          {card.title}
        </strong>
        {card.roomName && (
          <small className="text-[13px] text-sub">{card.roomName}</small>
        )}
        {card.detail && (
          <p className="m-0 text-sm [overflow-wrap:anywhere]">{card.detail}</p>
        )}
        <small className="text-[13px] text-sub">
          {card.first ? firstText(card) : card.effect}
        </small>
      </div>
      {card.openInRecord ? (
        <Button variant="outline" onClick={onOpenRecord}>
          기록 화면에서 고르기
        </Button>
      ) : (
        <>
          <div
            className="flex flex-wrap gap-2"
            role="group"
            aria-label="답 고르기"
          >
            {card.answers.map((a) => {
              const on = choice?.answer === a
              return (
                <Button
                  key={a}
                  variant={on ? "default" : "outline"}
                  aria-pressed={on}
                  onClick={() => (on ? onUnchoose() : onChoose(a))}
                >
                  {answerLabel(card, a)}
                  {on && <Check aria-label="고름" />}
                </Button>
              )
            })}
          </div>
          {choice && needsReason(choice.answer) && (
            <label className="flex flex-col gap-1 text-sm">
              사유(꼭 적어 주세요)
              <Textarea
                value={choice.reason ?? ""}
                onChange={(e) => onReason(e.target.value)}
                rows={2}
              />
            </label>
          )}
        </>
      )}
      <div className="modal-footer">
        <Button variant="ghost" onClick={onSummary}>
          요약 보기
        </Button>
        <Button variant="outline" onClick={onSkip}>
          나중에
        </Button>
        <Button onClick={onNext} disabled={Boolean(reasonMissing)}>
          다음
          <ChevronRight />
        </Button>
      </div>
    </div>
  )
}

function ResultStep({
  results,
  cards,
  onReview,
  onClose,
}: {
  results: readonly SendResult[]
  cards: readonly AnswerCard[]
  onReview: (requestId: string) => void
  onClose: () => void
}) {
  const ok = results.filter((r) => r.ok).length
  const failed = results.filter(
    (r): r is Extract<SendResult, { ok: false }> => !r.ok,
  )
  const titleOf = (id: string) =>
    cards.find((c) => c.requestId === id)?.title ?? "확인"
  return (
    <div className="flex flex-col gap-3">
      <p className="m-0">{ok}건을 보냈어요.</p>
      {failed.map((r) => (
        <div
          key={r.requestId}
          className="flex flex-wrap items-center gap-2 text-sm"
        >
          <span className="flex-1">
            {titleOf(r.requestId)} · {failureText(r)}
          </span>
          {cards.some((c) => c.requestId === r.requestId) && (
            <Button
              size="sm"
              variant="outline"
              onClick={() => onReview(r.requestId)}
            >
              다시 보기
            </Button>
          )}
        </div>
      ))}
      <div className="modal-footer">
        <Button onClick={onClose}>닫기</Button>
      </div>
    </div>
  )
}
