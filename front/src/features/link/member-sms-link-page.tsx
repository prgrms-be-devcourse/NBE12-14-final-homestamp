import { useEffect, useState } from "react"
import { Loader2, MessageSquare } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card } from "@/components/ui/card"
import { Logo } from "@/components/common/blocks"
import { ErrorState, LoadingState } from "@/components/common/states"
import { ApiError, errorMessage } from "@/api/errors"
import type { Account, AccountPatch } from "@/api/auth"
import type { HomeStampApi } from "@/api/types"
import { pathOfOpened, type NoticeOpened } from "@/api/member-sms-link"
import { SMS_OFF_MESSAGE, SMS_OFF_NOTE } from "@/features/member/account-panel"

// 회원 문자 링크 화면 `/r/:noticeId`(06 NOTI-3c·NOTI-8b, #533).
// - 로그인 전이면 내용 없이 [로그인하고 보기]와 [문자 그만 받기]만 보여요. 로그인해야 열려서 문자가 다른 사람에게 가도 내용이 드러나지 않아요
// - 로그인한 회원이 보면 바로 open을 불러요(처음이면 "열어 봤어요", 다시 열어도 같은 답). 상세 주소는 응답의 {roomRecordId, target}로만 만들어요
// - [로그인하고 보기]로 로그인했으면 open 뒤 바로 그 기록으로 가요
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
  const goRecord = opened ? () => onLeave(pathOfOpened(opened)) : undefined

  // [로그인하고 보기]로 들어왔으면 열자마자 그 기록으로 가요
  useEffect(() => {
    if (intent === "view" && opened) onLeave(pathOfOpened(opened))
  }, [intent, opened, onLeave])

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
  if (intent === "view") return <LoadingState label="기록을 여는 중이에요" />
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
      <Button
        type="button"
        disabled={busy}
        aria-describedby="member-sms-off-note"
        onClick={() => void stop()}
      >
        {busy && <Loader2 className="animate-spin" />}
        끄기
      </Button>
      <Button
        type="button"
        variant="outline"
        disabled={busy}
        onClick={onCancel}
      >
        취소
      </Button>
    </Card>
  )
}
