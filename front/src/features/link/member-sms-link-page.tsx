import { useEffect, useRef, useState } from "react"
import { Loader2, MessageSquare } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card } from "@/components/ui/card"
import { Logo } from "@/components/common/blocks"
import { ErrorState, LoadingState } from "@/components/common/states"
import { ApiError, errorMessage } from "@/api/errors"
import type { Account, AccountPatch } from "@/api/auth"
import type { HomeStampApi } from "@/api/types"
import {
  holdShown,
  pathOfOpened,
  routeOfOpened,
  shownScreenOf,
  type BatchItem,
  type NoticeOpened,
} from "@/api/member-sms-link"
import type { AnswerCard } from "@/api/answers"
import { SMS_OFF_MESSAGE, SMS_OFF_NOTE } from "@/features/member/account-panel"

// 회원 문자 링크 화면 `/r/:noticeId`(06 NOTI-3c·NOTI-8b, #533).
// - 로그인 전이면 내용 없이 [로그인하고 보기]와 [문자 그만 받기]만 보여요. 로그인해야 열려서 문자가 다른 사람에게 가도 내용이 드러나지 않아요
// - 로그인한 회원이 보면 바로 open을 불러요(처음이면 "열어 봤어요", 다시 열어도 같은 답). 상세 주소는 응답의 {roomRecordId, target}로만 만들어요
// - [로그인하고 보기]로 로그인했으면 open 뒤 바로 그 기록으로 가요
// - 모은 문자(NOTI-1)면 응답의 batch로 갈 곳을 정해요(#678 A 7298780547): 2건 이상은 "확인할 것 N건" 목록을 그린 뒤 shown,
//   1건은 shown 뒤 그 상세, 0건은 호실의 확인 카드("이 문자의 확인은 모두 끝났어요", shown 없음). 그리지 않은 요청은 열람으로 적지 않아요
// - 문자 설정은 [끄기]를 누를 때만 기존 POST /api/me(smsEnabled: false)로 바꿔요. 화면을 열거나 로그인하거나 open해도 바뀌지 않아요(NOTI-8b)
// - 번호는 지우지 않고 수신 거부 목록에도 넣지 않아요(그건 비회원 링크 /l의 그만 받기, NOTI-8a)

// 로그인 전에 고른 것. 로그인 뒤 그대로 이어 가요
export type MemberLinkIntent = "view" | "stop"

const NOT_FOUND_TITLE = "이 계정으로 열 수 있는 기록이 아니에요"
const NOT_FOUND_NOTE =
  "문자를 받은 계정으로 로그인했는지 확인해 주세요. 호실을 떠났거나 탈퇴했으면 열 수 없어요."
export const SMS_ALREADY_OFF = "이미 문자를 받지 않고 있어요"
const SMS_STOP_KEEP =
  "번호는 지우지 않아요. 가입·비밀번호 재설정 같은 인증번호 문자는 계속 가요."

type Opened =
  | { state: "ok"; opened: NoticeOpened }
  | { state: "notFound" }
  | { state: "error"; message: string }

interface Loaded {
  attempt: number
  outcome: Opened
}

const outcomeOf = (e: unknown): Opened =>
  e instanceof ApiError && e.code === "NOT_FOUND"
    ? { state: "notFound" }
    : { state: "error", message: errorMessage(e) }

export function MemberSmsLinkPage({
  noticeId,
  account,
  api,
  intent,
  onLogin,
  onUpdateAccount,
  onLeave,
}: {
  noticeId: string
  account: Account | null
  api: HomeStampApi
  intent?: MemberLinkIntent
  onLogin: (intent: MemberLinkIntent) => void
  onUpdateAccount: (patch: AccountPatch) => Promise<void>
  // 링크 화면을 닫고 앱의 그 주소로 가요(같은 사이트의 앱 경로만)
  onLeave: (path: string) => void
}) {
  return (
    <div className="guest-shell">
      <header>
        <Logo />
      </header>
      {account ? (
        <Member
          key={account.id}
          noticeId={noticeId}
          account={account}
          api={api}
          intent={intent}
          onUpdateAccount={onUpdateAccount}
          onLeave={onLeave}
        />
      ) : (
        <Card className="guest-cta">
          <div className="guest-banner">
            <MessageSquare size={22} aria-hidden />
            <div>
              <h1>문자로 받은 확인 요청이 있어요</h1>
              <p>로그인하면 그 기록으로 바로 가요.</p>
            </div>
          </div>
          <Button type="button" onClick={() => onLogin("view")}>
            로그인하고 보기
          </Button>
          <StopLink onClick={() => onLogin("stop")} />
        </Card>
      )}
    </div>
  )
}

// open 뒤 그 기록으로 가요. 목록은 BatchList가 그린 뒤에 적어요
// 기록 보기 연타·자동 이동(개발 모드의 두 번 실행 포함)이 겹쳐도 한 번 연 결과로는 한 번만 가요
const left = new WeakSet<NoticeOpened>()

function leaveFor(
  accountId: string,
  noticeId: string,
  opened: NoticeOpened,
  onLeave: (path: string) => void,
) {
  if (left.has(opened)) return
  left.add(opened)
  const route = routeOfOpened(opened)
  if (route.kind === "list") return
  // 한 건짜리 묶음은 그 요청을 그리는 화면이 그린 뒤 shown을 불러요(holdShown → useShownOnDisplay·markHeldShown)
  if (route.kind === "one")
    holdShown({
      accountId,
      roomId: opened.roomRecordId,
      path: route.path,
      ...shownScreenOf(route.item.target),
      requestIds: [route.item.requestId],
      openedNoticeId: noticeId,
    })
  onLeave(route.path)
}

function StopLink({ onClick }: { onClick: () => void }) {
  return (
    <Button
      type="button"
      variant="link"
      size="sm"
      className="muted"
      onClick={onClick}
    >
      문자 그만 받기
    </Button>
  )
}

function Member({
  noticeId,
  account,
  api,
  intent,
  onUpdateAccount,
  onLeave,
}: {
  noticeId: string
  account: Account
  api: HomeStampApi
  intent?: MemberLinkIntent
  onUpdateAccount: (patch: AccountPatch) => Promise<void>
  onLeave: (path: string) => void
}) {
  const [attempt, setAttempt] = useState(0)
  const [loaded, setLoaded] = useState<Loaded>()
  const [stopping, setStopping] = useState(intent === "stop")

  useEffect(() => {
    let alive = true
    api.openMemberNotice({ accountId: account.id }, noticeId).then(
      (opened) => {
        if (alive) setLoaded({ attempt, outcome: { state: "ok", opened } })
      },
      (e: unknown) => {
        if (alive) setLoaded({ attempt, outcome: outcomeOf(e) })
      },
    )
    return () => {
      alive = false
    }
  }, [api, account.id, noticeId, attempt])

  const current = loaded?.attempt === attempt ? loaded.outcome : undefined
  const opened = current?.state === "ok" ? current.opened : undefined
  const route = opened ? routeOfOpened(opened) : undefined
  const goRecord =
    opened && route?.kind !== "list"
      ? () => leaveFor(account.id, noticeId, opened, onLeave)
      : undefined

  // [로그인하고 보기]로 들어왔으면 열자마자 그 기록으로 가요(목록·끝남 화면은 그대로 보여요)
  const autoGo =
    intent === "view" && (route?.kind === "single" || route?.kind === "one")
  useEffect(() => {
    if (autoGo && opened) leaveFor(account.id, noticeId, opened, onLeave)
  }, [autoGo, opened, account.id, noticeId, onLeave])

  if (stopping)
    return (
      <StopSmsSetting
        account={account}
        onUpdateAccount={onUpdateAccount}
        onCancel={() => setStopping(false)}
        onDone={goRecord ?? (() => onLeave("/"))}
        doneLabel={goRecord ? "기록 보기" : "홈으로"}
      />
    )
  if (!current) return <LoadingState label="기록을 여는 중이에요" />
  if (current.state === "error")
    return (
      <ErrorState
        message={current.message}
        onRetry={() => setAttempt((n) => n + 1)}
      />
    )
  if (current.state === "notFound")
    return (
      <Card className="guest-cta" role="alert">
        <h2>{NOT_FOUND_TITLE}</h2>
        <p>{NOT_FOUND_NOTE}</p>
        <Button type="button" onClick={() => onLeave("/")}>
          홈으로
        </Button>
        <StopLink onClick={() => setStopping(true)} />
      </Card>
    )
  // [로그인하고 보기]면 위에서 바로 가요. 그동안 같은 화면을 보여요
  if (autoGo) return <LoadingState label="기록을 여는 중이에요" />
  if (route?.kind === "list")
    return (
      <BatchList
        api={api}
        accountId={account.id}
        roomId={opened!.roomRecordId}
        noticeId={noticeId}
        items={route.items}
        onLeave={onLeave}
        onStop={() => setStopping(true)}
      />
    )
  if (route?.kind === "done")
    return (
      <Card className="guest-cta" role="status">
        <h2>이 문자의 확인은 모두 끝났어요</h2>
        <p>남은 확인이 있으면 호실의 확인 카드에서 볼 수 있어요.</p>
        <Button type="button" onClick={() => onLeave(route.path)}>
          호실로 가기
        </Button>
        <StopLink onClick={() => setStopping(true)} />
      </Card>
    )
  return (
    <Card className="guest-cta">
      <div className="guest-banner">
        <MessageSquare size={22} aria-hidden />
        <div>
          <h1>문자로 받은 확인 요청이에요</h1>
          <p>
            기록을 열어 확인해 주세요. 열어 보기만 해서는 답한 것으로 남지
            않아요.
          </p>
        </div>
      </div>
      <Button type="button" onClick={goRecord}>
        기록 보기
      </Button>
      <StopLink onClick={() => setStopping(true)} />
    </Card>
  )
}

// 모은 문자에 담긴 확인할 것 목록. 카드 제목은 내가 답할 것(#471 확인 목록과 같은 API)에서 가져오고, 없으면 기본 이름을 써요.
// 목록을 실제로 그린 뒤 한 번만 shown을 불러요(이 목록의 요청만, 다시 그려도 다시 부르지 않음)
function BatchList({
  api,
  accountId,
  roomId,
  noticeId,
  items,
  onLeave,
  onStop,
}: {
  api: HomeStampApi
  accountId: string
  roomId: string
  noticeId: string
  items: readonly BatchItem[]
  onLeave: (path: string) => void
  onStop: () => void
}) {
  const [cards, setCards] = useState<AnswerCard[]>()
  const sent = useRef(false)

  useEffect(() => {
    let alive = true
    api.answers.list({ accountId }).then(
      ({ cards }) => {
        if (alive) setCards(cards)
      },
      () => {
        if (alive) setCards([])
      },
    )
    return () => {
      alive = false
    }
  }, [api, accountId])

  const ready = cards !== undefined
  useEffect(() => {
    if (!ready || sent.current) return
    sent.current = true
    void api
      .markRequestsShown(
        { accountId },
        roomId,
        items.map((i) => i.requestId),
        noticeId,
      )
      .catch(() => undefined)
  }, [ready, api, accountId, roomId, items, noticeId])

  if (!ready) return <LoadingState label="확인할 것을 불러오는 중이에요" />
  return (
    <Card className="guest-cta">
      <h1>{`확인할 것 ${items.length}건`}</h1>
      <p>
        하나씩 열어 확인해 주세요. 열어 보기만 해서는 답한 것으로 남지 않아요.
      </p>
      <ul className="grid gap-2">
        {items.map((item) => {
          // 홈의 줄에는 요청 ID가 없어 종류·대상으로 찾아요(같은 대상의 여러 요청도 종류가 달라 갈림)
          const card = cards.find(
            (c) =>
              c.roomId === roomId &&
              c.kind === item.kind &&
              c.targetKind === item.target.kind &&
              c.targetId === item.target.id,
          )
          return (
            <li key={item.requestId}>
              <Button
                type="button"
                variant="outline"
                className="w-full justify-start"
                onClick={() =>
                  onLeave(
                    pathOfOpened({ roomRecordId: roomId, target: item.target }),
                  )
                }
              >
                {card?.title ?? "확인 요청"}
                {card?.detail && (
                  <span className="muted">{` · ${card.detail}`}</span>
                )}
              </Button>
            </li>
          )
        })}
      </ul>
      <StopLink onClick={onStop} />
    </Card>
  )
}

type Step =
  | { step: "confirm" }
  | { step: "sending" }
  | { step: "done" }
  | { step: "failed"; message: string }

// 문자 설정 끄기 확인(03 K "회원의 문자 설정" 끌 때 안내). 이미 꺼져 있으면 바꾸지 않아요
function StopSmsSetting({
  account,
  onUpdateAccount,
  onCancel,
  onDone,
  doneLabel,
}: {
  account: Account
  onUpdateAccount: (patch: AccountPatch) => Promise<void>
  onCancel: () => void
  onDone: () => void
  doneLabel: string
}) {
  // 끈 뒤에는 account.smsEnabled도 false가 되므로, 이 화면에서 끈 것인지 따로 둬요
  const [s, setS] = useState<Step>({ step: "confirm" })
  const stop = async () => {
    setS({ step: "sending" })
    try {
      await onUpdateAccount({ smsEnabled: false })
      setS({ step: "done" })
    } catch (e) {
      setS({ step: "failed", message: errorMessage(e) })
    }
  }
  if (s.step === "done")
    return (
      <Card className="guest-cta" role="status">
        <h2>문자를 그만 받아요</h2>
        <p>{SMS_OFF_MESSAGE}</p>
        <Button type="button" onClick={onDone}>
          {doneLabel}
        </Button>
      </Card>
    )
  if (!account.smsEnabled)
    return (
      <Card className="guest-cta" role="status">
        <h2>{SMS_ALREADY_OFF}</h2>
        <p>
          알림은 서비스 안에서 받아요. 다시 받으려면 내 정보의 문자 설정에서 켜
          주세요.
        </p>
        <Button type="button" onClick={onDone}>
          {doneLabel}
        </Button>
      </Card>
    )
  const busy = s.step === "sending"
  return (
    <Card className="guest-cta">
      <h2>문자를 그만 받을까요?</h2>
      <p id="member-sms-off-note">{SMS_OFF_NOTE}</p>
      <p className="muted">{SMS_STOP_KEEP}</p>
      {s.step === "failed" && (
        <p role="alert" className="text-sm text-destructive">
          {s.message}
        </p>
      )}
      <div className="actions justify-end">
        <Button
          type="button"
          variant="outline"
          disabled={busy}
          onClick={onCancel}
        >
          취소
        </Button>
        <Button
          type="button"
          disabled={busy}
          aria-describedby="member-sms-off-note"
          onClick={() => void stop()}
        >
          {busy && <Loader2 className="animate-spin" />}
          끄기
        </Button>
      </div>
    </Card>
  )
}
