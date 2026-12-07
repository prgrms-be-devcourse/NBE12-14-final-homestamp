import { RightsGuideLink } from "@/features/member/rights-guide"
import { useEffect, useState, useSyncExternalStore } from "react"
import { ImageOff, Link2 } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card } from "@/components/ui/card"
import { Logo, Panel } from "@/components/common/blocks"
import { ErrorState, LoadingState } from "@/components/common/states"
import { ApiError } from "@/api/errors"
import {
  readLinkToken,
  viewLink,
  type LinkPhoto,
  type LinkRecord,
  type LinkSide,
  type LinkView,
} from "@/api/link-view"
import { erasedPhotoText } from "@/lib/photos"
import { withSubject } from "@/lib/words"
import { StopSms } from "./stop-sms"

// 문자 링크로 여는 화면(S-16, 06 LINK-1·2, 08 11장). 가입 전에도 링크가 가리킨 것 하나만 읽기로 보여요.
// - 보이는 범위·상태 문구는 서버(#303)가 정해서 줘요. 화면은 다시 고르거나 문구를 만들지 않아요
// - 이름(가린 이름 포함)·호실 별칭·번호·금액은 응답에 없고 화면도 보이지 않아요(03 6-1). 사람은 측 말(세입자 / 집주인)로만 가리켜요
// - 링크를 보낸 측(머리 문구)과 기록·경과를 쓴 측(서버가 준 문구)은 따로예요
// - 답하기·고치기 버튼은 없어요(LINK-1b). 답하려면 가입·로그인한 뒤 초대받은 번호로 연결해요(03 B "연결 확인")
// - 맨 아래 작게 [문자 그만 받기](NOTI-8a). 열 수 없는 링크·열다 실패한 화면에서도 보여요(무효 링크의 그만 받기도 서버가 받음)

const subscribeHash = (onChange: () => void) => {
  window.addEventListener("hashchange", onChange)
  return () => window.removeEventListener("hashchange", onChange)
}

type Outcome =
  | { state: "ok"; view: LinkView }
  | { state: "invalid" }
  | { state: "error"; message: string }

// 어느 토큰·몇 번째 시도의 결과인지 함께 둬요. 토큰이 바뀌면 앞 링크의 결과를 보이지 않아요
interface Loaded {
  token: string
  attempt: number
  outcome: Outcome
}

const TOO_MANY =
  "잠깐 사이에 너무 많이 열었어요. 1분쯤 뒤에 다시 시도해 주세요."
const SERVER_ERROR =
  "잠시 문제가 생겨 링크를 열지 못했어요. 잠시 뒤 다시 시도해 주세요."

function outcomeOf(e: unknown): Outcome {
  if (e instanceof ApiError) {
    // 못 여는 이유는 모두 같은 LINK_INVALID예요(없는 토큰·무효·기록 없음, 06 LINK-2). 이유를 짐작해 보이지 않아요
    if (e.code === "LINK_INVALID") return { state: "invalid" }
    if (e.status === 0) return { state: "error", message: e.message }
    // 조회 한도(06 LINK-2c). nginx가 본문 없이 줄 수도 있어 문구를 화면이 정해요
    if (e.status === 429) return { state: "error", message: TOO_MANY }
  }
  // 서버 내부 오류는 무효 링크가 아니에요. 다시 시도할 수 있게 둬요
  return { state: "error", message: SERVER_ERROR }
}

// 로그인 복원이 아직 끝나지 않았을 때(#411 리뷰). 회원인지 몰라 가입·로그인·앱으로 가기 대신 확인 중이나 다시 불러오기를 보여요
export type SessionCheck = { error?: string; onRetry: () => void }

export function LinkViewPage({
  member,
  session,
  onSignup,
  onLogin,
  onContinue,
}: {
  // 로그인한 회원이 연 경우. 가입·로그인 대신 받은 초대로 이어 가요
  member: boolean
  session?: SessionCheck
  onSignup: () => void
  onLogin: () => void
  onContinue: () => void
}) {
  const token = useSyncExternalStore(subscribeHash, readLinkToken)
  const [attempt, setAttempt] = useState(0)
  const [loaded, setLoaded] = useState<Loaded>()

  useEffect(() => {
    if (!token) return
    let alive = true
    viewLink(token).then(
      (view) => {
        if (alive) setLoaded({ token, attempt, outcome: { state: "ok", view } })
      },
      (e: unknown) => {
        if (alive) setLoaded({ token, attempt, outcome: outcomeOf(e) })
      },
    )
    return () => {
      alive = false
    }
  }, [token, attempt])

  const current =
    loaded && loaded.token === token && loaded.attempt === attempt
      ? loaded.outcome
      : undefined
  const retry = () => setAttempt((n) => n + 1)

  return (
    <div className="guest-shell">
      <header>
        <Logo />
      </header>
      {!token ? (
        <Invalid
          member={member}
          session={session}
          onLogin={onLogin}
          onContinue={onContinue}
        />
      ) : !current ? (
        <LoadingState label="링크를 여는 중이에요" />
      ) : current.state === "invalid" ? (
        <Invalid
          member={member}
          session={session}
          onLogin={onLogin}
          onContinue={onContinue}
        />
      ) : current.state === "error" ? (
        <ErrorState message={current.message} onRetry={retry} />
      ) : (
        <Shown
          view={current.view}
          member={member}
          session={session}
          onSignup={onSignup}
          onLogin={onLogin}
          onContinue={onContinue}
          onReload={retry}
        />
      )}
      {token && <StopSms key={token} token={token} />}
      {/* 링크 손님도 개인정보·권리 요청 안내를 볼 수 있어요(OPS-6). 주요 흐름을 막지 않는 맨 아래 보조 링크 */}
      <footer className="mt-6 text-center">
        <RightsGuideLink />
      </footer>
    </div>
  )
}

function Invalid({
  member,
  session,
  onLogin,
  onContinue,
}: {
  member: boolean
  session?: SessionCheck
  onLogin: () => void
  onContinue: () => void
}) {
  return (
    <Card className="guest-cta" role="alert">
      <h2>더 이상 열 수 없는 링크예요</h2>
      <p className="text-sm leading-relaxed text-body">
        링크를 보낸 분께 새 링크를 요청해 주세요. 이미 회원이라면 로그인해서
        호실 기록을 확인할 수 있어요.
      </p>
      {!session && (
        <div className="mt-2 flex flex-wrap gap-2">
          {member ? (
            <Button type="button" variant="outline" onClick={onContinue}>
              앱으로 가기
            </Button>
          ) : (
            <Button type="button" variant="outline" onClick={onLogin}>
              이미 회원이라면 로그인
            </Button>
          )}
        </div>
      )}
    </Card>
  )
}

const sideWord = (side: LinkSide) => (side === "TENANT" ? "세입자" : "집주인")
const otherSide = (side: LinkSide): LinkSide =>
  side === "TENANT" ? "LANDLORD" : "TENANT"
const placeOf = (v: LinkView) =>
  [v.sido, v.sigungu, v.dong].filter(Boolean).join(" ")

const dayTime = new Intl.DateTimeFormat("ko-KR", {
  timeZone: "Asia/Seoul",
  month: "numeric",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
})
const day = new Intl.DateTimeFormat("ko-KR", {
  timeZone: "Asia/Seoul",
  month: "numeric",
  day: "numeric",
})

// 서버는 Instant를 주지만, 읽을 수 없는 값이 와도 화면 전체가 멈추지 않게 날짜만 비워요
const formatted = (f: Intl.DateTimeFormat, at: string) => {
  const date = new Date(at)
  return Number.isNaN(date.getTime()) ? "" : f.format(date)
}

function Shown({
  view,
  member,
  session,
  onSignup,
  onLogin,
  onContinue,
  onReload,
}: {
  view: LinkView
  member: boolean
  session?: SessionCheck
  onSignup: () => void
  onLogin: () => void
  onContinue: () => void
  onReload: () => void
}) {
  if (view.kind === "SETTLEMENT_INVITE")
    return (
      <Card className="guest-cta">
        <h2>퇴거 정산 확인 요청이 있어요</h2>
        <p>금액과 항목은 가입하고 호실에 연결한 뒤에 볼 수 있어요.</p>
        <Join
          member={member}
          session={session}
          signup="가입하고 확인하기"
          login="이미 회원이에요: 로그인하고 확인하기"
          onSignup={onSignup}
          onLogin={onLogin}
          onContinue={onContinue}
        />
      </Card>
    )
  const yourSide = view.yourSide
  // 호실 초대·기록 링크는 받는 측을 늘 줘요(06 4-4). 없으면 측을 짐작하지 않고 서버 오류로 보여요
  if (!yourSide || (view.kind === "RECORD" && !view.record))
    return <ErrorState message={SERVER_ERROR} onRetry={onReload} />
  if (view.kind === "ROOM_INVITE" || !view.record)
    return (
      <Card className="guest-cta">
        <div className="guest-banner">
          <Link2 size={22} aria-hidden />
          <div>
            <h1>
              {placeOf(view)}의 한 호실에{" "}
              {yourSide === "TENANT" ? "세입자로" : "집주인으로"} 초대받았어요
            </h1>
            <p>
              가입한 뒤 초대받은 번호로 인증하면 이 호실에 연결할지 고를 수
              있어요.
            </p>
          </div>
        </div>
        <Join
          member={member}
          session={session}
          signup="가입하고 연결하기"
          login="이미 회원이에요: 로그인하고 연결하기"
          onSignup={onSignup}
          onLogin={onLogin}
          onContinue={onContinue}
        />
      </Card>
    )
  const record = view.record
  return (
    <>
      <div className="guest-banner">
        <Link2 size={22} aria-hidden />
        <div>
          <h1>
            {placeOf(view)}의 한 호실 ·{" "}
            {withSubject(sideWord(otherSide(yourSide)))} 보낸 기록이에요
          </h1>
          <p>이 링크가 가리킨 기록 하나만 보여요.</p>
        </div>
      </div>
      <RecordView record={record} onReload={onReload} />
      {view.hasMoney && (
        <p className="muted">
          이 건에 수리비 기록이 있어요 · 가입하면 볼 수 있어요
        </p>
      )}
      <Card className="guest-cta">
        <p>여기서 보기만 해서는 답한 것으로 남지 않아요</p>
        <p className="text-xs text-sub">
          앱을 설치하지 않아도 웹에서 바로 확인할 수 있어요.
        </p>
        <Join
          member={member}
          session={session}
          signup="가입하고 응답하기"
          login="이미 회원이에요: 로그인하고 응답하기"
          signupNote="이메일과 휴대폰 인증, 약 2분"
          onSignup={onSignup}
          onLogin={onLogin}
          onContinue={onContinue}
        />
      </Card>
    </>
  )
}

function Join({
  member,
  session,
  signup,
  login,
  signupNote,
  onSignup,
  onLogin,
  onContinue,
}: {
  member: boolean
  session?: SessionCheck
  signup: string
  login: string
  signupNote?: string
  onSignup: () => void
  onLogin: () => void
  onContinue: () => void
}) {
  if (session)
    return session.error ? (
      <ErrorState message={session.error} onRetry={session.onRetry} />
    ) : (
      <LoadingState label="로그인 상태를 확인하는 중이에요" />
    )
  if (member)
    return (
      <div className="flex flex-col gap-2">
        <p className="muted">
          가입할 때 인증한 번호가 초대받은 번호와 같으면 앱의 받은 초대에서
          연결할 수 있어요.
        </p>
        <Button onClick={onContinue}>앱으로 가기</Button>
      </div>
    )
  return (
    <div className="flex flex-col gap-2">
      <Button onClick={onSignup}>{signup}</Button>
      {signupNote && <p className="muted">{signupNote}</p>}
      <Button variant="outline" onClick={onLogin}>
        {login}
      </Button>
    </div>
  )
}

function RecordView({
  record,
  onReload,
}: {
  record: LinkRecord
  onReload: () => void
}) {
  return (
    <Panel title={record.title ?? record.partName ?? "공유한 기록"}>
      {record.statusLines.length > 0 && (
        <ul
          aria-label="전체 상태"
          className="mb-3 flex flex-wrap gap-1.5 text-xs"
        >
          {record.statusLines.map((line, i) => (
            <li
              key={i}
              className="inline-flex items-center rounded-full bg-tag px-2.5 py-1 font-semibold text-body"
            >
              {line}
            </li>
          ))}
        </ul>
      )}
      {record.description && (
        <p className="mb-3 whitespace-pre-wrap text-sm leading-relaxed text-body [overflow-wrap:anywhere]">
          {record.description}
        </p>
      )}
      {record.photos.length > 0 && (
        <Photos photos={record.photos} onReload={onReload} />
      )}
      {record.items.length > 0 && (
        <ol aria-label="항목" className="mt-3 flex flex-col gap-3">
          {record.items.map((item, i) => (
            <li
              key={i}
              className="flex flex-col gap-2 rounded-[12px] border border-line bg-white p-3.5"
            >
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <h3 className="text-base font-bold text-ink">
                  {item.partName}
                </h3>
                <p>
                  <strong className="inline-flex rounded-full bg-brand-soft px-2.5 py-0.5 text-xs font-semibold text-brand">
                    {item.statusLine}
                  </strong>
                </p>
              </div>
              {item.description && (
                <p className="whitespace-pre-wrap text-sm leading-relaxed text-body [overflow-wrap:anywhere]">
                  {item.description}
                </p>
              )}
              {item.photos.length ? (
                <Photos photos={item.photos} onReload={onReload} />
              ) : (
                <p className="muted text-xs">사진 없음</p>
              )}
            </li>
          ))}
        </ol>
      )}
      {record.history.length > 0 && (
        <section
          aria-label="경과"
          className="mt-5 border-t border-line pt-4 text-sm"
        >
          <h3 className="mb-2 font-bold text-ink">경과</h3>
          <ul className="flex flex-col gap-1.5 text-sub">
            {record.history.map((h, i) => (
              <li key={i} className="leading-relaxed">
                <time
                  dateTime={h.at}
                  className="mr-1.5 font-medium text-ink tabular-nums"
                >
                  {formatted(dayTime, h.at)}
                </time>
                {h.label}
              </li>
            ))}
          </ul>
        </section>
      )}
    </Panel>
  )
}

// 지운 사진의 흔적(03 불변식 16, 08 사진 지우기). 회원 화면·내려받기와 같은 말(lib/photos erasedPhotoText)이에요.
// 다른 사람의 요청으로 지웠으면 측을 보이지 않아요. 사유가 없으면 예전처럼 개인정보 때문에 지운 사진으로 봐요
function erasedLine(photo: LinkPhoto) {
  const at = photo.erasedAt ? formatted(day, photo.erasedAt) : ""
  return erasedPhotoText(
    { side: photo.erasedSide, reason: photo.erasedReason ?? "PRIVACY" },
    at,
  )
}

// 주소 만료(expiresAt)가 지났는지. 만료가 없으면 지난 것으로 보지 않아요
function expired(photo: LinkPhoto) {
  return photo.expiresAt !== null && Date.parse(photo.expiresAt) <= Date.now()
}

// 사진 주소는 5분만 열려요. 못 불러온 사진은 사진이 없는 것과 다르게 알리고, 링크를 다시 열어 새 주소를 받아요
function Photos({
  photos,
  onReload,
}: {
  photos: LinkPhoto[]
  onReload: () => void
}) {
  const [failed, setFailed] = useState<ReadonlySet<string>>(new Set())
  return (
    <div className="mt-1 flex flex-wrap items-start gap-2.5" aria-label="사진">
      {photos.map((photo) =>
        photo.erased || !photo.thumbUrl ? (
          <div
            key={photo.id}
            className="rounded-lg border border-dashed border-line bg-soft px-3 py-2 text-xs text-sub"
            data-photo="erased"
          >
            {erasedLine(photo)}
          </div>
        ) : failed.has(photo.id) ? (
          <div
            key={photo.id}
            className="flex flex-wrap items-center gap-2 rounded-lg border border-line bg-soft px-3 py-2 text-xs text-body"
            data-photo="failed"
            role="alert"
          >
            <ImageOff size={16} aria-hidden />
            <span>사진을 불러오지 못했어요</span>
            <Button
              type="button"
              size="sm"
              variant="outline"
              onClick={onReload}
            >
              다시 불러오기
            </Button>
          </div>
        ) : (
          <a
            key={photo.id}
            href={photo.originalUrl ?? photo.thumbUrl}
            target="_blank"
            rel="noopener noreferrer"
            referrerPolicy="no-referrer"
            title="원본 사진 새 창에서 보기"
            className="inline-block overflow-hidden rounded-lg border border-line bg-soft focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand"
            onClick={(event) => {
              // 화면을 오래 열어 두면 주소가 끝나 있어요. 끝난 주소는 열지 않고 링크를 다시 열어 새 주소를 받아요
              if (expired(photo)) {
                event.preventDefault()
                onReload()
              }
            }}
          >
            <img
              src={photo.thumbUrl}
              alt="기록 사진"
              width={96}
              height={96}
              loading="lazy"
              referrerPolicy="no-referrer"
              className="block h-24 w-24 object-cover transition-opacity hover:opacity-90"
              onError={() => setFailed((prev) => new Set(prev).add(photo.id))}
            />
          </a>
        ),
      )}
    </div>
  )
}
