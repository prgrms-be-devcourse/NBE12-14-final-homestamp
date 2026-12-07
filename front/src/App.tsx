import {
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useRef,
  useState,
  useSyncExternalStore,
} from "react"
import { clearTakenAt } from "@/lib/photos"
import { Download, Plus, ShieldCheck } from "lucide-react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@/components/ui/dialog"
import { Panel } from "@/components/common/blocks"
import {
  type Role,
  type Repair,
  type DemoState,
  type Inspection,
  type Room,
  type PartPhoto,
  type RecordTarget,
  type Notice as InAppNotice,
  other,
} from "@/data/demo"
import { READY } from "@/api/connected"
import { NotReady } from "@/components/common/not-ready"
import { parsePath, useRouter, type Page } from "@/lib/router"
import { roomOptions } from "@/lib/room-options"
import {
  ErrorState,
  LoadingState,
  NotFoundState,
} from "@/components/common/states"
import {
  noticeDestination,
  noticeDetailTab,
  noticeRecordName,
} from "@/lib/notice-destination"
import type { DetailTab } from "@/features/repair/repair-detail"
import { SentRequestsProvider } from "@/components/common/sent-line"
import { HomePage } from "@/pages/home-page"
import { CounterpartNotice } from "@/components/common/counterpart-notice"
import { RoomsPage } from "@/pages/rooms-page"
import { RepairsPage } from "@/pages/repairs-page"
import type { SharedKind } from "@/pages/share-page"
import { isLinkViewPath } from "@/api/link-view"
import { RightsPage } from "@/features/member/rights-guide"
import { TRIAL_SETTLED_NOTE } from "@/lib/trial-notice"
import { isRightsPath } from "@/lib/rights-path"
import type { MemberLinkIntent } from "@/features/link/member-sms-link-page"

const NotificationsPage = lazy(() =>
  import("@/pages/notifications-page").then((m) => ({
    default: m.NotificationsPage,
  })),
)
const RepairDetailPage = lazy(() =>
  import("@/pages/repair-detail-page").then((m) => ({
    default: m.RepairDetailPage,
  })),
)
const InspectionPage = lazy(() =>
  import("@/pages/inspection-page").then((m) => ({
    default: m.InspectionPage,
  })),
)
const ConnectionPage = lazy(() =>
  import("@/pages/connection-page").then((m) => ({
    default: m.ConnectionPage,
  })),
)
const TimelinePage = lazy(() =>
  import("@/pages/timeline-page").then((m) => ({
    default: m.TimelinePage,
  })),
)
const SharePage = lazy(() =>
  import("@/pages/share-page").then((m) => ({
    default: m.SharePage,
  })),
)
const LinkViewPage = lazy(() =>
  import("@/features/link/link-view-page").then((m) => ({
    default: m.LinkViewPage,
  })),
)
const MemberSmsLinkPage = lazy(() =>
  import("@/features/link/member-sms-link-page").then((m) => ({
    default: m.MemberSmsLinkPage,
  })),
)
const RoomDownload = lazy(() =>
  import("@/features/download/room-download").then((m) => ({
    default: m.RoomDownload,
  })),
)
import { AccountPanel } from "@/features/member/account-panel"
import {
  clearShown,
  dropShown,
  leaveShown,
  memberNoticeIdOf,
  pathOfOpened,
} from "@/api/member-sms-link"
import { markHeldShown } from "@/features/link/use-shown-on-display"
import { hasAction, type RoomAction } from "@/api/actions"
import { ApiProvider } from "@/api"
import { useApi } from "@/api/hooks"
import type { AnswerCard, HomeStaleRepair } from "@/api/answers"
import { HomeConfirmCard } from "@/components/common/confirm-card"
import { HomeActionRow } from "@/components/common/home-action-row"
import { needsFinalConfirm } from "@/lib/final-confirm"
import { MoreMenu } from "@/components/common/more-menu"
import { RequestsShownDialog } from "@/components/common/requests-shown-dialog"
import { clearAllDrafts } from "@/lib/answer-draft"
import { WITHDRAWN_MESSAGE } from "@/features/member/withdraw-text"
import { answerRecordName, recordRoute } from "@/lib/answer-cards"
import { repairStub } from "@/api/http-repair-view"
import {
  rejectInvitation,
  SHARE_CONSENT_VERSION,
  withAccountPhone,
} from "@/api/http-invitations"
import { errorMessage, shouldReload } from "@/api/errors"
import { createApi } from "@/api/create-api"
import {
  inspectionIdIn,
  noRequest,
  post,
  type ActionOptions,
  type RecordRequest,
  type RoomLoad,
} from "@/api/records"
import { endpoints } from "@/api/endpoints"
import { RoomEndCard } from "@/features/room/room-end-card"
import { SharingButtons } from "@/features/room/sharing-card"
import { moveOutEndsNow, roomEndView } from "@/lib/room-end"
import { createAuth, type Account, type AuthApi } from "@/api/auth"
import { AuthScreen } from "@/features/auth/auth-screen"
import { TermsReconfirmDialog } from "@/features/member/terms-reconfirm-dialog"
import { ReceivedInvitations } from "@/features/room/received-invitations"
import { PartPhotoContent } from "@/features/photo/part-photo-content"
import { maskOf } from "@/lib/photo-privacy"
import { HomeMoneyNotice } from "@/features/payment/home-money-notice"
import { moneyLinesOf, useRoomMoneyLeft } from "@/api/home-money"
import {
  answerStepText,
  firstAnswerOf,
  useHomeAnswers,
} from "@/api/home-answers"
import { RepairAfterForm } from "@/features/repair/repair-after-form"
import { ReinviteForm } from "@/features/room/reinvite-form"
import { ConnectForm } from "@/features/room/connect-form"
import { InviteForm } from "@/features/room/invite-form"
import { SettlementItemForm } from "@/features/settlement/settlement-item-form"
import { RoomForm } from "@/features/room/room-form"
import { InspectionItemForm } from "@/features/inspection/inspection-item-form"
import {
  RepairCreateForm,
  type RepairPrefill,
} from "@/features/repair/repair-create-form"
import { syncRepairSettlements, isAlone } from "@/lib/repair-rules"
import {
  inspectionStatus,
  sessionOf,
  kindLabel,
  requestInspectionAll,
} from "@/lib/inspection-rules"
import {
  canAccessRoom,
  isPreJoin,
  partsLockedReason,
  canSeeInspection,
  declineInvitation,
  canReceiveInvitation,
  isSettlementInvitation,
  recordLinkView,
  sideOf,
  inviteeSide,
} from "@/lib/workflows"
import { nextForMe, serverMoneyView } from "@/lib/repair-stage"
import "./App.css"
import "./readability.css"
import "./service.css"
import { sideName, sideText, withObject, withSubject } from "@/lib/words"
import { statusText } from "@/lib/plain-words"
import { connectionText } from "@/lib/workflows"

// 상대 초대를 보낼 수 있나. 초대 API(06 4-3 invite)가 연결 목록에 들어온 뒤에만 열어요(아직이면 [알리기]가 막다른 길)
const CAN_INVITE = READY.invite()
// "집주인이"·"세입자가"처럼 받침에 맞는 조사
import { Notice } from "@/components/common/notice"
import { Welcome } from "@/features/room/welcome"
import { RoomPartsCard } from "@/features/room/room-parts-card"
import { SideMenu } from "@/components/common/side-menu"
import { AppTopbar } from "@/components/common/app-topbar"
import { PageHeading } from "@/components/common/page-heading"
import { MobileTabbar } from "@/components/common/mobile-tabbar"
import { SubTabs } from "@/components/common/sub-tabs"
import { Toast } from "@/components/common/toast"
import {
  activeTabOf,
  pageAfterRoomChange,
  pageIntro,
  pageTitleOf,
  subTabsByGroup,
} from "@/components/common/app-nav"

// 브라우저가 주소 변경을 막는 환경에서도 화면 동작은 계속되게 합니다.
function replaceUrl(_state: null, _title: string, url: string) {
  try {
    window.history.replaceState(null, "", url)
  } catch {
    /* 주소 표시만 바뀌지 않음 */
  }
}
type Modal =
  | "repair"
  | "room"
  | "inspection"
  | "invite"
  | "settlement"
  | "account"
  | "after"
  | "connect"
  | "reinvite"
  | "parts"
  | "download"
  | "room-end"
  | "room-sharing"
  | null

// 호실이 하나도 없을 때 화면 계산에 쓰는 빈 호실(화면에는 나타나지 않아요)
const NO_ROOM: Room = {
  id: "",
  name: "",
  address: "",
  since: "",
  status: "거주 중",
  connection: "연결 전",
  received: false,
}

// 앱 진입점: 로그인 전에는 로그인·가입, 로그인 뒤에는 내 호실. 가입 전 링크 열람은 /l·/r/ 링크 화면(LinkViewPage)이 맡아요(#225).
// 기록은 api(서버, api/create-api)로, 계정·인증은 api/auth(서버)로 처리해요.
export default function App() {
  const [api] = useState(() => createApi())
  const [auth] = useState(() => createAuth())
  const [account, setAccount] = useState<Account | null>(null)
  const [restoring, setRestoring] = useState(true)
  // 새로고침 뒤 로그인 복원이 연결 오류·서버 오류로 실패했을 때의 안내. 로그아웃하지 않고 다시 시도하게 해요(#191)
  const [restoreError, setRestoreError] = useState<string>()
  const [restoreTry, setRestoreTry] = useState(0)
  const [authOpen, setAuthOpen] = useState(false)
  // 문자 링크(/l#토큰, S-16)로 들어왔는지. 가입·로그인을 마치거나 [받은 초대 보기]를 누르면 링크 화면을 닫고 홈으로 가요
  const [linkOpen, setLinkOpen] = useState(isLinkViewPath)
  const [authMode, setAuthMode] = useState<"signup" | "login">("signup")
  // 회원 문자 링크(/r/{통지 ID}, NOTI-3c)로 들어왔는지. 로그인 전에는 주소를 그대로 두어 로그인 뒤 같은 통지를 열어요.
  // 돌아올 주소는 /r/{UUID} 모양만 받아요(memberNoticeIdOf). 화면을 떠나면 open 응답으로 만든 앱 주소로 바꿔요
  const [memberNoticeId, setMemberNoticeId] = useState(() => memberNoticeIdOf())
  const [memberIntent, setMemberIntent] = useState<MemberLinkIntent>()
  // 쓰는 중에 세션이 끝나 로그인 화면으로 보낼 때의 안내(LOGIN_REQUIRED·REFRESH_REUSED 문구)
  const [ended, setEnded] = useState<string>()
  useEffect(() => {
    // 공개 안내(/rights)는 로그인과 상관없어 복원(refresh·me)을 부르지 않아요. 새 탭에서 refresh 토큰을 돌리지 않게요
    if (isRightsPath()) return
    let alive = true
    auth.restore().then(
      (a) => {
        if (!alive) return
        setAccount(a)
        setRestoring(false)
      },
      (e: unknown) => {
        if (alive) setRestoreError(errorMessage(e))
      },
    )
    return () => {
      alive = false
    }
  }, [auth, restoreTry])
  // 토큰 만료 뒤 재발급도 실패하면 로그인 화면으로 보내요. 주소는 그대로 두어 다시 로그인하면 보던 화면으로 돌아와요
  useEffect(
    () =>
      auth.onSessionEnd((e) => {
        setAccount(null)
        setAuthOpen(true)
        setEnded(e.message)
        // 회원 문자 링크에서 로그인 전에 고른 것은 다시 로그인하면 묻지 않고 링크 화면부터 보여요
        setMemberIntent(undefined)
      }),
    [auth],
  )
  // 링크 화면을 떠나면 주소에서 토큰(#)을 지워요. 연결은 토큰이 아니라 인증한 번호로 받은 초대에서 해요(06 4-3 invitations)
  const leaveLink = () => {
    replaceUrl(null, "", "/")
    setLinkOpen(false)
  }
  // 회원 문자 링크 화면을 닫고 앱 주소로 가요. 뒤로 가기로 링크 화면에 돌아오지 않게 주소를 바꿔 써요
  const leaveMemberLink = useCallback((path: string) => {
    replaceUrl(null, "", path)
    setMemberNoticeId(undefined)
    setMemberIntent(undefined)
  }, [])
  const retryRestore = () => {
    setRestoreError(undefined)
    setRestoreTry((n) => n + 1)
  }
  // 문자 링크는 로그인과 상관없는 공개 열람이라 로그인 복원을 기다리지 않고, 복원이 실패해도 열어요(#411 리뷰).
  // 복원이 끝나기 전에는 회원인지 몰라 가입·로그인 대신 확인 중이나 다시 불러오기를 보여요(누르면 복원 화면에 갇히지 않게)
  // 개인정보·권리 요청 공개 안내(/rights, OPS-6). 로그인 복원과 상관없이 바로 열고 서버를 부르지 않아요
  if (isRightsPath()) return <RightsPage />
  if (linkOpen && !authOpen)
    return (
      <Suspense fallback={<LoadingState label="링크를 여는 중이에요" />}>
        <LinkViewPage
          member={Boolean(account)}
          session={
            restoring
              ? { error: restoreError, onRetry: retryRestore }
              : undefined
          }
          onSignup={() => {
            setAuthMode("signup")
            setAuthOpen(true)
          }}
          onLogin={() => {
            setAuthMode("login")
            setAuthOpen(true)
          }}
          onContinue={leaveLink}
        />
      </Suspense>
    )
  if (restoring)
    return (
      <div className="auth-loading">
        {restoreError ? (
          <ErrorState message={restoreError} onRetry={retryRestore} />
        ) : (
          <LoadingState label="HomeStamp를 여는 중이에요" />
        )}
      </div>
    )
  // 회원 문자 링크(/r/)는 로그인해야 열려요. 로그인 전에는 내용 없이 로그인·문자 그만 받기만 보여요(#533)
  if (memberNoticeId) {
    if (!account && authOpen)
      return (
        <AuthScreen
          key="member-link"
          auth={auth}
          initialMode="login"
          backLabel="문자 링크 화면으로"
          onDone={(a) => {
            setAccount(a)
            setAuthOpen(false)
            setEnded(undefined)
          }}
          onBack={() => {
            setAuthOpen(false)
            setEnded(undefined)
            setMemberIntent(undefined)
          }}
          notice={
            ended ??
            "문자로 받은 기록을 보려면 로그인해 주세요. 문자를 받은 번호로 가입한 계정이에요."
          }
        />
      )
    return (
      <Suspense fallback={<LoadingState label="링크를 여는 중이에요" />}>
        <MemberSmsLinkPage
          noticeId={memberNoticeId}
          account={account}
          api={api}
          intent={memberIntent}
          onLogin={(intent) => {
            setMemberIntent(intent)
            setAuthOpen(true)
          }}
          onUpdateAccount={async (patch) => {
            setAccount(await auth.updateAccount(patch))
          }}
          onLeave={leaveMemberLink}
        />
      </Suspense>
    )
  }
  if (!account && (!linkOpen || authOpen))
    return (
      <AuthScreen
        key={linkOpen ? `link-${authMode}` : "auth"}
        auth={auth}
        initialMode={ended ? "login" : linkOpen ? authMode : "login"}
        onDone={(a) => {
          setAccount(a)
          setAuthOpen(false)
          setEnded(undefined)
          if (linkOpen) leaveLink()
        }}
        onBack={
          linkOpen
            ? () => {
                setAuthOpen(false)
                setEnded(undefined)
              }
            : undefined
        }
        notice={
          ended ??
          (linkOpen
            ? "링크로 받은 기록에 답하거나 호실에 연결하려면 가입한 뒤, 초대받은 번호로 인증해 주세요."
            : undefined)
        }
      />
    )
  return (
    <ApiProvider api={api} accountId={account?.id}>
      <HomeStampApp
        key={account?.id ?? "guest"}
        account={account}
        auth={auth}
        onAccountChange={setAccount}
        onRequireAuth={() => setAuthOpen(true)}
        // 로그아웃이 서버에서 끝났을 때만 로그인 화면으로 가요. 실패하면 오류를 내 계정 창에 알리고 로그인 상태를 지켜요
        onLogout={() =>
          auth.logout().then(() => {
            // 확인 카드에서 고르고 보내지 않은 것은 로그아웃하면 지워요(03 1-4 "로그아웃하면 지움")
            clearAllDrafts()
            clearShown()
            replaceUrl(null, "", "/")
            setAccount(null)
            // 만료된 세션을 로그아웃하다 재발급이 401이면 세션 끝 안내가 함께 오지만, 사람이 고른 로그아웃이라 안내하지 않아요
            setEnded(undefined)
          })
        }
        // 탈퇴(KEEP-4c)에 성공하면 서버가 모든 기기 토큰을 폐기해서, 로그아웃처럼 정리하고 로그인 전 화면에서 알려요
        onWithdraw={(password) =>
          auth.withdraw(password).then(() => {
            clearAllDrafts()
            clearShown()
            replaceUrl(null, "", "/")
            setAccount(null)
            setEnded(WITHDRAWN_MESSAGE)
          })
        }
      />
    </ApiProvider>
  )
}

function HomeStampApp({
  account,
  auth,
  onAccountChange,
  onRequireAuth,
  onLogout,
  onWithdraw,
}: {
  account: Account | null
  auth: AuthApi
  onAccountChange: (a: Account) => void
  onRequireAuth: () => void
  onLogout: () => Promise<void>
  onWithdraw: (password: string) => Promise<void>
}) {
  const accountId = account?.id
  // 바뀐 약관 다시 확인(CONS-4a). 이 화면은 계정마다 새로 그려져(key) 로그인·복원 직후 확인할 문구가 있으면 먼저 열어요(03 6-2)
  const [termsOpen, setTermsOpen] = useState(() =>
    Boolean(account?.pendingAcknowledgements.length),
  )
  // 상태를 바꾸는 요청이 TERMS_UPDATE_REQUIRED로 거절되면 확인할 문구를 다시 받아 확인 창을 열어요.
  // 거절된 요청은 그 화면이 오류로 안내하고, 확인한 뒤에도 다시 보내지 않아요(사람이 다시 눌러요)
  useEffect(
    () =>
      auth.onTermsRequired(() => {
        auth.reload().then(
          (a) => {
            onAccountChange(a)
            if (a.pendingAcknowledgements.length) setTermsOpen(true)
          },
          () => undefined,
        )
      }),
    [auth, onAccountChange],
  )
  // 계정이 바뀌면 앞 계정이 고른 사진의 촬영 시각을 비워요(lib/photos, #371 리뷰)
  useEffect(() => clearTakenAt(), [accountId])
  const api = useApi()
  // 공용 입력 창이 수리 건을 바꾸면 상세 화면이 다시 불러오게 올리는 번호
  const [repairTick, setRepairTick] = useState(0)
  const [staleRepairs, setStaleRepairs] = useState<HomeStaleRepair[]>()
  // 화면·호실·수리 건은 주소(/rooms, /rooms/:roomId/...)에 둡니다. 뒤로 가기·새로고침·주소 공유가 그대로 동작해요.
  const [route, navigate] = useRouter({
    page: "rooms",
    roomId: "",
    repairId: "",
  })
  const { page, repairId } = route
  // 모은 문자 링크의 남은 한 건을 맡긴 주소가 아닌 곳으로 옮겼으면 버려요(#678, 그 상세를 보지 않음)
  useEffect(() => {
    leaveShown()
  }, [route])
  // 화면이 읽는 호실 기록은 기록 API에서 받아요(목업은 저장소, HTTP는 서버에서 받아 둔 것)
  const db = useSyncExternalStore(
    api.records.subscribe,
    api.records.getSnapshot,
  )
  // 확인할 일 줄의 기록 이름(하자 제목). 받아 둔 수리 건에서만 찾아요(UX 후보 2, lib/answer-cards)
  const allRepairs = db.repairs
  const answerName = useCallback(
    (c: AnswerCard) => answerRecordName(c, allRepairs),
    [allRepairs],
  )
  // 알림 줄의 기록 이름도 같은 규칙(lib/notice-destination noticeRecordName)
  const noticeName = useCallback(
    (n: InAppNotice) => noticeRecordName(n, allRepairs),
    [allRepairs],
  )
  // 내 호실 목록을 이 계정으로 한 번 받았나(성공·실패 모두). 받기 전에는 주소의 호실이 목록에 없어도
  // '찾을 수 없음' 대신 불러오는 중으로 보여요(F-4). 받은 뒤에도 없으면 지금처럼 '찾을 수 없음'이에요
  const [roomsLoadedFor, setRoomsLoadedFor] = useState("")
  useEffect(() => {
    if (accountId)
      api.records
        .load({ accountId })
        .catch((e) => toast(errorMessage(e)))
        .finally(() => setRoomsLoadedFor(accountId))
  }, [api, accountId])
  // 호실에 들어가면 그 호실 상세(입주일·availableActions)와 수리 건 목록을 새로 받아요(GET /api/rooms/{id}, /repair-cases).
  // 같은 호실 안에서는 수리 건 목록·홈에 들어갈 때만 다시 받아, 상세에서 행동한 뒤 돌아오면 바뀐 상태가 보여요.
  // 수리 상세·돈·점검 화면은 자기 데이터를 따로 받거나 아직 목록을 쓰지 않아 다시 받지 않아요(#293 리뷰). 목업은 할 일이 없어요
  const listing = page === "repairs" || page === "money" || page === "home"
  const inRoom = page !== "rooms" && page !== "notifications"
  const loadedRoom = useRef("")
  useEffect(() => {
    // 호실 밖(내 호실 목록·알림)으로 나가면 비워, 같은 호실에 다시 들어올 때(상세로 바로 들어와도) 새로 받아요.
    // 라우터는 호실 밖 화면에서도 앞서 본 roomId를 이어 두므로(지금 보는 호실) roomId만으로는 알 수 없어요
    if (!accountId || !route.roomId || !inRoom) {
      loadedRoom.current = ""
      return
    }
    const key = `${accountId}:${route.roomId}`
    if (loadedRoom.current === key && !listing) return
    loadedRoom.current = key
    const roomId = route.roomId
    // 다른 받기(행동 뒤 다시 받기 등)에 밀려 이번 결과가 없으면 한 번 더 받아 그 결과로 정해요(한 번만)
    const settle = (loaded: RoomLoad | void, retried: boolean) => {
      // 모은 문자 링크의 남은 한 건: 이번 받기로 그 화면의 데이터가 실제로 들어왔을 때만 그 요청을 열람(#678).
      // 더 늦은 받기에 밀렸으면 그 받기가 정해요. 호실이 404면 아무 화면도 그리지 않아 버려요.
      // 수리 건·정산은 그 화면이 자기 데이터를 받아 그린 뒤에 불러요(맡긴 화면이 달라 여기서는 꺼내지 않음)
      if (!loaded) {
        if (!retried)
          api.records.loadRoom({ accountId }, roomId).then(
            (l) => settle(l, true),
            () => dropShown(roomId),
          )
        return
      }
      if (!loaded.room) {
        dropShown(roomId)
        return
      }
      markHeldShown(api, accountId, roomId, "room")
      if (loaded.timeline) markHeldShown(api, accountId, roomId, "timeline")
      else dropShown(roomId, "timeline")
      // 점검이 없으면 점검 화면은 입주일 입력만 그려요(needMoveInDate). 그 호실의 점검을 이번에 받았을 때만
      if (loaded.inspections)
        markHeldShown(api, accountId, roomId, "inspection")
      else dropShown(roomId, "inspection")
    }
    api.records.loadRoom({ accountId }, roomId).then(
      (loaded) => settle(loaded, false),
      (e) => {
        dropShown(roomId)
        toast(errorMessage(e))
      },
    )
  }, [api, accountId, route.roomId, listing, inRoom])
  // 퇴거·정산 화면에 들어가면 그 호실의 정산만 받아요(GET /api/rooms/{id}/settlement, #509). 홈·호실 받기는 정산을 받지 않아요.
  // 화면 안에서 행동한 뒤에는 기록 API가 그 호실의 정산을 다시 받아요
  const inCheckout = page === "checkout"
  const [settlementLoadFailed, setSettlementLoadFailed] = useState<string>()
  const [settlementLoadTick, setSettlementLoadTick] = useState(0)
  useEffect(() => {
    if (!accountId || !route.roomId || !inCheckout) return
    const roomId = route.roomId
    let alive = true
    // 모은 문자 링크의 남은 한 건이 정산이면, 이번에 그 호실의 정산을 받아 그린 뒤에만 열람(#678).
    // 앞서 받아 둔 정산으로는 적지 않아요. 받지 못했거나 아직 열지 않았으면 버리고, 다른 받기에 밀렸으면 한 번 더 받아 정해요
    const settle = (
      loaded: "loaded" | "none" | "failed" | void,
      retried: boolean,
    ) => {
      if (!alive) return
      if (loaded)
        setSettlementLoadFailed(loaded === "failed" ? roomId : undefined)
      if (loaded === "loaded")
        markHeldShown(api, accountId, roomId, "settlement")
      else if (loaded || retried) dropShown(roomId, "settlement")
      else
        void api.records
          .loadSettlement({ accountId }, roomId)
          .then((l) => settle(l, true))
    }
    void api.records
      .loadSettlement({ accountId }, roomId)
      .then((l) => settle(l, false))
    return () => {
      alive = false
    }
  }, [api, accountId, route.roomId, inCheckout, settlementLoadTick])
  // 내 호실: 내가 만들었거나 연결을 수락한 호실. 호실마다 내 측(임차인/임대인)은 연결로 정해져요.
  const myRooms = db.rooms.filter((r) => {
    const s = sideOf(r, accountId)
    return Boolean(s && canAccessRoom(r, s))
  })
  const roomId = route.roomId || myRooms[0]?.id || ""
  const setRepairId = (id: string) =>
    navigate((r) => ({ ...r, repairId: id }), false)
  // 받은 초대를 여는 화면(가입·연결 전). 기록 한 건 공유 데모 주소(?share=·?inspection=·?photo=)는 지웠어요(#225)
  const [guest, setGuest] = useState(false)
  const [sharedKind, setSharedKind] = useState<SharedKind>("invite")
  const [inviteRoomId, setInviteRoomId] = useState("")
  const [inviteTarget, setInviteTarget] = useState<
    { kind: "repair" | "inspection"; id: string } | undefined
  >()
  // 재발 등록: 양측 확인으로 끝난 수리 건을 참조하는 새 수리 건(상태와 규칙 D 재발)
  const [repairPrefill, setRepairPrefill] = useState<RepairPrefill>()
  // 상대가 연결 전인 호실에서 하자를 등록한 뒤 "알릴까요?"를 물을 수리 건(06 S-10 "첫 초대 전 | 등록 뒤 …")
  const [shareAskId, setShareAskId] = useState("")
  // [나중에]·닫기로 넘긴 호실. 같은 접속 동안 그 호실에서는 하자를 더 남겨도 다시 묻지 않아요(UX-7). 새로고침하면 다시 물어요
  const shareAskDeclined = useRef(new Set<string>())
  const declineShareAsk = () => {
    shareAskDeclined.current.add(room.id)
    setShareAskId("")
  }
  // 방금 만든 호실에서 "지금 초대할까요?"를 물을 호실. 호실을 만들어도 상대 번호는 저장만 되고 초대는 따로라(06 4-3 POST /api/rooms)
  // 만든 직후 한 번 물어요. 그 호실 상세가 와서 서버가 초대(invite)를 허락할 때만 열려요
  const [inviteAskRoomId, setInviteAskRoomId] = useState("")
  // 홈 [수리 건에서 기록하기]가 넘긴 지불 창 미리 채움. 그 수리 건 상세에만 넘기고(다른 수리 건에서 앞 금액으로 열리지 않게),
  // 상세가 서버 수리비 칸을 받으면 열었든 못 열었든 다 쓴 것으로 버려요(#772)
  // 알림에서 연 수리 건의 처음 탭(원인 설명 응답 → 진행·이력, 수리비 이견 → 수리비). 그 건 상세에 한 번만 넘겨요
  const [noticeTab, setNoticeTab] = useState<{
    repairId: string
    tab: DetailTab
  }>()
  const [moneyPrefill, setMoneyPrefill] = useState<{
    repairId: string
    from: Role
    to: Role
    amount: number
  }>()

  // 지금 열린 입력 창(입력 상태는 창 부품마다 따로 가져요)
  const [modal, setModal] = useState<Modal>(null)
  // 방금 연결한 호실: 그 호실의 확인할 것을 "확인할 것 N건"으로 보여요(06 LINK-1e, #751)
  const [connectedRoomId, setConnectedRoomId] = useState<string>()
  const closeConnectedRequests = useCallback(
    () => setConnectedRoomId(undefined),
    [],
  )
  // 방금 다시 공유한 호실: 연결을 마친 화면과 같은 "확인할 것 N건"을 보여요(06 CONS-3k, #314)
  const [resumedRoomId, setResumedRoomId] = useState<string>()
  const closeResumedRequests = useCallback(
    () => setResumedRoomId(undefined),
    [],
  )
  const [message, setMessage] = useState("")
  const [filter, setFilter] = useState(() =>
    page === "money" ? "수리비 남음" : "전체",
  )
  const [search, setSearch] = useState("")
  // 점검 창이 입주(in)·퇴거(out) 중 어느 쪽인지. 화면 이동과 점검 창이 같이 써요
  const [kind, setKind] = useState<"in" | "out">("in")
  const [pending, setPending] = useState<{
    text: string
    confirm: () => Promise<boolean>
  } | null>(null)
  const [confirming, setConfirming] = useState(false)
  // 없는 호실 주소면 첫 호실 화면 대신 '찾을 수 없는 기록'을 보여 줘요(남의 호실도 같은 응답, 명세 4-3).
  const routeRoom = db.rooms.find((r) => r.id === roomId)
  const room = routeRoom ?? NO_ROOM
  const repairListed = db.repairs.some(
    (r) => r.id === repairId && r.roomId === roomId,
  )
  // 목록을 받기 전(주소로 바로 연 상세)이나 목록을 다시 받기 전(방금 등록한 건)에도 상세 주소로 열고,
  // 상세 화면이 서버에서 받아요(#179, #290). 남의 수리 건·없는 건이면 상세 화면이 서버의 404를 받아 '찾을 수 없음'을 보여요.
  // 빼면 그 두 경우에 '찾을 수 없음'이 잠깐 떴다가 바뀌어서 남겨요(#364). 그동안 '내 차례'는 waiting 없이 상태로 셉니다(lib/turn)
  const serverOnlyRepair =
    page === "detail" && Boolean(routeRoom) && repairId !== "" && !repairListed
  const roomsLoading =
    roomsLoadedFor !== accountId && route.roomId !== "" && !routeRoom
  const routeMissing =
    Boolean(route.notFound) ||
    (route.roomId !== "" && !routeRoom) ||
    (page === "detail" && !repairListed && !serverOnlyRepair)
  const repair =
    db.repairs.find((r) => r.id === repairId) ??
    (serverOnlyRepair ? repairStub(repairId, roomId) : undefined)
  // HTTP의 받은 초대(GET /api/invitations)는 내 호실 목록 밖이라 따로 받아 둬요. 서버가 내 인증 번호로 온 것만 주니
  // 그 번호를 넣어 목업과 같은 받은 초대 확인을 지나게 해요(api/http-invitations)
  const invitationRooms = withAccountPhone(
    db.invitations ?? [],
    account?.phone ?? "",
  )
  const sharedRoom = [...db.rooms, ...invitationRooms].find(
    (r) => r.id === inviteRoomId,
  )
  // 지금 화면의 내 쪽: 연결된 호실이면 연결된 쪽, 초대받은 호실이면 초대받는 자리. 수동으로 바꾸지 않아요.
  const roleRoom = guest && sharedRoom ? sharedRoom : routeRoom
  const role: Role =
    sideOf(roleRoom, accountId) ?? (roleRoom ? inviteeSide(roleRoom) : "임차인")
  // 기록 바꾸기는 모두 기록 API로 보내요. request는 06 4장의 주소, 나머지는 목업이 서버 대신 쓰는 값이에요.
  // 실패하면 한 줄 안내를 띄우고 false를 돌려줘요.
  const send = (
    request: RecordRequest,
    by: Role,
    text: string,
    update: (d: DemoState) => void,
    options: ActionOptions,
  ) =>
    accountId
      ? api.records
          .send({ accountId }, { request, role: by, text, update, options })
          .then(
            (made): { id?: string } => made,
            (e): false => {
              toast(errorMessage(e))
              return false
            },
          )
      : Promise.resolve<false>(false)
  const act = (
    request: RecordRequest,
    text: string,
    update: (d: DemoState) => void,
    notify = true,
    eventRoomId = roomId,
    connecting = false,
    privateTo?: Role,
    target?: RecordTarget,
  ) =>
    send(request, role, text, update, {
      notify,
      roomId: eventRoomId,
      connecting,
      privateTo,
      target,
    })
  // 공유 그만두기·다시 공유하기(06 4-3, CONS-3, #314). 호실 홈 카드와 설정 공유 내역이 같이 써요.
  // 설정 창 안에서도 부르므로 commit과 달리 입력 창을 닫지 않아요
  const stopSharing = (id: string) =>
    act(
      post(endpoints.stopSharing(id)),
      "공유 그만두기",
      (d) => {
        const r = d.rooms.find((r) => r.id === id)
        if (r?.server) r.server.myStatus = "SHARING_STOPPED"
      },
      true,
      id,
    ).then((made) => {
      if (!made) return false
      toast("공유를 그만뒀어요.")
      return true
    })
  const resumeSharing = (id: string, seenRecordCount: number) =>
    act(
      post(endpoints.resumeSharing(id), {
        consentVersion: SHARE_CONSENT_VERSION,
        seenRecordCount,
      }),
      "다시 공유하기 · 기록 공유 동의",
      (d) => {
        const r = d.rooms.find((r) => r.id === id)
        if (r?.server) r.server.myStatus = "CONNECTED"
      },
      true,
      id,
    ).then((made) => {
      if (!made) return false
      toast("다시 공유했어요.")
      // 다시 공유를 마친 화면: 그 호실의 확인할 것을 "확인할 것 N건"으로 보여요(06 CONS-3k, 08 "다시 공유를 마친 화면")
      setResumedRoomId(id)
      return true
    })
  // 바뀐 공유 동의 문구로 다시 동의(03 6-2, CONS-2c). 기록은 더하지 않고 동의 한 줄만 남아요
  const reconsentSharing = (id: string) =>
    act(
      post(endpoints.shareConsent(id), {
        consentVersion: SHARE_CONSENT_VERSION,
      }),
      "기록 공유 동의(바뀐 문구)",
      (d) => {
        const r = d.rooms.find((r) => r.id === id)
        if (r?.server?.availableActions)
          r.server.availableActions = r.server.availableActions.filter(
            (a) => a !== "reconsent-sharing",
          )
      },
      false,
      id,
    ).then((made) => {
      if (!made) return false
      toast("바뀐 문구로 공유에 동의했어요.")
      return true
    })
  const sessionPhone = account?.phone ?? ""
  const hasRoomAccess =
    Boolean(sideOf(room, accountId)) && canAccessRoom(room, role)
  const accessibleRooms = myRooms
  // 받은 초대: 가입할 때 인증한 번호로 온, 아직 연결하지 않은 초대
  const receivedInvitations = account
    ? [...db.rooms, ...invitationRooms].filter(
        (r) =>
          !sideOf(r, accountId) &&
          canReceiveInvitation(r, inviteeSide(r), account.phone),
      )
    : []
  const visibleInspections = db.inspections.filter((i) =>
    canSeeInspection(i, role),
  )
  const repairs = hasRoomAccess
    ? db.repairs.filter((r) => r.roomId === roomId)
    : []
  const events = hasRoomAccess
    ? db.events.filter(
        (e) => e.roomId === roomId && (!e.privateTo || e.privateTo === role),
      )
    : []
  // 알림을 보일지: 홈·배지·알림 목록이 같은 기준을 써요
  const canSeeNotice = (n: InAppNotice) => {
    // 계정 알림(호실 없음, 번호 인증 해제 등)은 서버가 내 것만 줘요
    if (!n.roomId) return true
    const r = db.rooms.find((x) => x.id === n.roomId)
    const s = sideOf(r, accountId)
    // 서버 알림은 받는 측(to)이 없어요: 서버가 이미 내 알림만 줘요. 목업은 받는 측으로 걸러요
    return Boolean(r && s && (!n.to || s === n.to) && canAccessRoom(r, s))
  }
  const notices = db.notices.filter(canSeeNotice)
  const unread = db.unreadNoticeCount ?? notices.filter((n) => !n.read).length
  const settlements = hasRoomAccess
    ? db.settlements.filter((s) => s.roomId === roomId)
    : []
  const openCount = repairs.filter((r) => r.status !== "처리 완료").length
  // 수리비 정리가 남은 수리 건은 서버 판단(GET /api/me/home moneyLeft, 06 MONEY-5, #369)을 그대로 써요.
  // 화면에서 다시 판정하지 않고, 이 호실 목록에 있는 수리 건만 그려요(볼 수 없게 된 건은 빠짐). 기록이 늘면 다시 읽어요
  const moneyState = useRoomMoneyLeft(
    accountId,
    hasRoomAccess ? roomId : undefined,
    // 홈·수리 목록에 들어올 때, 공용 입력 창이 수리 건을 바꿨을 때, 기록이 늘었을 때 다시 읽어요
    `${listing}:${repairTick}:${events.length}`,
  )
  // 호실 카드의 다음 할 일이 맨 위 "내가 답할 것"과 어긋나지 않게 호실마다 답할 요청을 세요(GET /api/me/home toAnswer, #800)
  const homeAnswers = useHomeAnswers(
    accountId,
    `${listing}:${repairTick}:${events.length}`,
  )
  const moneyLines = moneyLinesOf(moneyState)
  const moneyLineOf = new Map(
    moneyLines.map((m) => [m.repairCaseId, m] as const),
  )
  const moneyLeft = repairs.filter((r) => moneyLineOf.has(r.id))
  // 정산 완료 또는 상대 기록에 합류한 '합류 전 기록'은 읽기만
  const readOnly = room.status === "정산 완료" || isPreJoin(room)
  // 수리 목록 카드의 처리 완료 건 "정리 남음"/"끝남"(#778, C 7332781665). 서버가 판단하는 호실은 moneyLeft에 있는지로 고르고,
  // 읽는 중·실패면 "고침"까지만. 정산 완료 호실은 끝남, 합류 전 기록·서버에 없는 판은 지금처럼 화면 계산이에요
  const repairMoney = serverMoneyView(moneyState, {
    settled: room.status === "정산 완료",
    preJoin: isPreJoin(room),
  })
  // 합류한 상대 기록의 이름(서버는 어느 기록에 합류했는지 주지 않아 HTTP에서는 비어 있어요)
  const joinedName = db.rooms.find((x) => x.id === room.preJoinOf)?.name
  // 호실 단위 버튼(초대·하자 등록·거주 종료)은 서버가 준 availableActions로만 그려요(GET /api/rooms/{id}).
  const roomActions = api.actions.room(room, role, { guest, readOnly })
  const roomHas = (a: RoomAction) => hasAction(roomActions, a)
  // 입주 점검 작성 중에는 상대에게 내용 대신 '작성 중'만 보입니다(부위 사진 포함).
  const partPhotos = db.partPhotos.filter(
    (p) =>
      p.roomId === roomId &&
      hasRoomAccess &&
      !(
        sessionOf(room, p.kind)?.status === "작성 중" &&
        sessionOf(room, p.kind)!.author !== role &&
        p.author === sessionOf(room, p.kind)!.author
      ),
  )
  const inspectionItems = db.inspections.filter(
    (i) =>
      i.roomId === roomId && i.kind === (page === "inspection" ? "in" : "out"),
  )
  // 잠금: 처음 점검 항목이 모두 확인·이견·상대 미확인(정정으로 추가·삭제된 항목은 제외, lib/inspection-rules)
  // 점검은 입주·퇴거 각각 호실당 하나(상태와 규칙 H). 화면에 맞는 쪽의 점검 상태
  const sessKind: "in" | "out" = page === "checkout" ? "out" : "in"
  const session = sessionOf(room, sessKind)
  const moveIn = inspectionStatus(
    room,
    db.inspections.filter((i) => i.roomId === roomId && i.kind === sessKind),
    sessKind,
  )
  const moveInMine = !session || session.author === role
  // 입주 점검은 점검 전체 단위로 잠깁니다. 퇴거 점검은 기존 항목 기준 그대로.
  const inspectionLocked = moveIn === "잠김"
  // INSP-2b: 입주일이 비어 있는 호실은 입주 점검을 시작하기 전에 입주일부터 받아요(그 전에는 시작하는 버튼을 숨김)
  const needMoveInDate = page === "inspection" && !session && !room.since
  // 호실마다 다음에 할 일 한 줄(홈·호실 목록 공통)
  // 홈에서 행을 누르면 해당 화면을 열어요
  const nextAction = (r: Room) => {
    const text = nextStep(r)
    if (text.startsWith("상대를 초대"))
      return CAN_INVITE ? () => go("connection") : undefined
    if (text.startsWith("입주 점검"))
      return () => {
        setKind("in")
        go("inspection")
      }
    if (text.startsWith("퇴거 정산")) return () => go("checkout")
    if (text.startsWith("진행 중인 수리")) return () => go("repairs")
    if (text.startsWith("확인할 일")) {
      const card = firstAnswerOf(homeAnswers, r.id)
      if (!card) return undefined
      // 그 호실의 가장 먼저 열린 요청을 답하는 화면으로(홈 확인 카드와 같은 규칙, lib/answer-cards recordRoute)
      return () => openAnswerRecord(card)
    }
    return undefined
  }
  const nextStep = (r: Room) => {
    // HTTP: 서버가 고른 코드에 문구만 붙여요(06 4-3 nextStep). 초대·입주 점검·수리 건수 코드는 서버가 그 기능에서 더해요(#190)
    const code = r.server?.nextStep
    if (code)
      return code === "SETTLE"
        ? "퇴거 정산을 마무리해 주세요"
        : code === "READ_ONLY"
          ? r.server?.joinedAway
            ? "합류 전 기록이에요 · 읽기 전용"
            : "정산이 끝난 기록이에요 · 읽기 전용"
          : (answerStepText(homeAnswers, r.id) ?? "새로 답할 일이 없어요")
    const openRepairs = db.repairs.filter(
      (x) => x.roomId === r.id && x.status !== "처리 완료",
    ).length
    return r.status === "정산 완료"
      ? "정산이 끝난 기록이에요 · 읽기 전용"
      : r.connection === "연결 전"
        ? "상대를 초대해 같은 기록을 함께 보세요"
        : !sessionOf(r, "in")
          ? "입주 점검을 시작해 보세요"
          : r.status === "거주 종료"
            ? "퇴거 정산을 마무리해 주세요"
            : openRepairs
              ? `진행 중인 수리 ${openRepairs}건`
              : (answerStepText(homeAnswers, r.id) ?? "새로 답할 일이 없어요")
  }
  // 하자·수리 통합 목록의 필터별 건수
  const tabCount = (v: string) =>
    v === "전체"
      ? repairs.length
      : v === "내 차례"
        ? repairs.filter((r) => nextForMe(r, role)).length
        : v === "수리비 남음"
          ? moneyLeft.length
          : v === "진행 중"
            ? repairs.filter((r) => r.status !== "처리 완료").length
            : repairs.filter((r) => r.status === "처리 완료").length
  function go(p: Page) {
    if (p === "inspection") setKind("in")
    else if (p === "checkout") setKind("out")
    const targetPage: Page = p === "money" ? "repairs" : p
    navigate((r) => ({ ...r, page: targetPage, roomId: r.roomId || roomId }))
    setSearch("")
    setFilter(p === "money" ? "수리비 남음" : "전체")
    window.scrollTo({ top: 0 })
  }
  function openRoom(id: string) {
    navigate((r) => ({ ...r, roomId: id, page: "home" }))
    setSearch("")
    setFilter("전체")
    window.scrollTo({ top: 0 })
  }
  // 확인 카드의 [기록 화면에서 고르기]: 그 요청에 답하는 기존 화면으로(lib/answer-cards recordRoute, #510)
  function openAnswerRecord(c: AnswerCard) {
    const to = recordRoute(c)
    if (to.page === "detail") {
      navigate((r) => ({
        ...r,
        roomId: c.roomId,
        repairId: to.repairId,
        page: "detail",
      }))
    } else {
      if (to.page === "inspection") setKind("in")
      else if (to.page === "checkout") setKind("out")
      navigate((r) => ({ ...r, roomId: c.roomId, page: to.page }))
    }
    setSearch("")
    setFilter("전체")
    window.scrollTo({ top: 0 })
  }
  // 대상이 있는 알림은 회원 문자 링크와 같은 기준으로 해당 기록을 열어요.
  function openNotice(n: InAppNotice) {
    const roomId = n.roomId
    if (!roomId) {
      open("account")
      return
    }
    const target =
      n.target ??
      (n.repairId ? { kind: "REPAIR_CASE", id: n.repairId } : undefined)
    const moveOut =
      target?.kind === "INSPECTION"
        ? db.rooms.find((r) => r.id === roomId)?.moveOut?.server?.id ===
          target.id
        : target?.kind === "INSPECTION_ITEM" &&
          db.inspections.some(
            (i) =>
              i.roomId === roomId && i.id === target.id && i.kind === "out",
          )
    if (moveOut) {
      setKind("out")
      navigate((r) => ({ ...r, roomId, page: "checkout" }))
    } else if (target) {
      if (target.kind === "INSPECTION" || target.kind === "INSPECTION_ITEM")
        setKind("in")
      const tab = noticeDetailTab(n.topic)
      setNoticeTab(
        tab && target.kind === "REPAIR_CASE"
          ? { repairId: target.id, tab }
          : undefined,
      )
      navigate((r) =>
        parsePath(pathOfOpened({ roomRecordId: roomId, target }), r),
      )
    } else {
      const to = noticeDestination(n)
      if (to.page === "checkout") {
        setKind("out")
        navigate((r) => ({ ...r, roomId, page: "checkout" }))
      } else {
        navigate((r) => ({ ...r, roomId, page: "timeline" }))
      }
    }
    setSearch("")
    setFilter("전체")
    window.scrollTo({ top: 0 })
  }
  // 입력 창 열기. 창마다 칸 상태를 따로 가져서, 열 때마다 처음 값으로 시작해요.
  function open(m: Modal) {
    if (m === "repair") setRepairPrefill(undefined)
    setModal(m)
  }
  const toastTimerRef = useRef<number | undefined>(undefined)
  function toast(text: string) {
    setMessage(text)
    window.clearTimeout(toastTimerRef.current)
    toastTimerRef.current = window.setTimeout(() => setMessage(""), 5500)
  }
  function commit(
    request: RecordRequest,
    text: string,
    update: (d: DemoState) => void,
    eventRoomId = roomId,
    privateTo?: Role,
    recordTarget?: RecordTarget,
  ): Promise<boolean> {
    const targetRoom = db.rooms.find((r) => r.id === eventRoomId)
    if (
      targetRoom &&
      !(sideOf(targetRoom, accountId) && canAccessRoom(targetRoom, role))
    ) {
      toast("호실 연결 후에 기록할 수 있어요.")
      return Promise.resolve(false)
    }
    if (needsFinalConfirm(text)) {
      if (modal === "room-end") setModal(null)
      setPending({
        text,
        confirm: () =>
          act(
            request,
            text,
            update,
            !privateTo,
            eventRoomId,
            false,
            privateTo,
            recordTarget,
          ).then(Boolean),
      })
      return Promise.resolve(true)
    }
    // 저장 결과(성공 true, 실패 false)를 돌려줘요. 창이 기다렸다가 성공일 때만 닫게요(실패면 쓴 내용을 그대로 둬요)
    return act(
      request,
      text,
      update,
      !privateTo,
      eventRoomId,
      false,
      privateTo,
      recordTarget,
    ).then((ok) => {
      if (!ok) return false
      toast("기록했어요.")
      setModal(null)
      return true
    })
  }
  function openReceivedInvite(invitation: Room) {
    if (
      !account ||
      !canReceiveInvitation(invitation, inviteeSide(invitation), account.phone)
    )
      return
    setInviteRoomId(invitation.id)
    setGuest(true)
    if (isSettlementInvitation(invitation)) {
      setSharedKind("settlement")
      open("connect")
      return
    }
    void send(
      noRequest("받은 초대 열람(GET /api/invitations 때 서버가 남겨요)"),
      inviteeSide(invitation),
      "링크 열람",
      (d) => recordLinkView(d, invitation.id),
      { roomId: invitation.id, connecting: true },
    )
    setSharedKind("invite")
    open("connect")
  }
  function rejectReceivedInvite() {
    if (
      !account ||
      !sharedRoom ||
      !canReceiveInvitation(sharedRoom, role, account.phone)
    )
      return
    // 서버가 거절을 받은 뒤에만 창을 닫고 알려요. 실패하면 send가 오류를 알리고 창은 그대로 둬요
    return act(
      rejectInvitation(sharedRoom),
      "호실 연결 거절 · 제 집이 아니에요",
      (d) =>
        declineInvitation(
          d.rooms.find((r) => r.id === sharedRoom.id)!,
          role,
          account.phone,
        ),
      true,
      sharedRoom.id,
      true,
    ).then((ok) => {
      if (!ok) return
      setGuest(false)
      setModal(null)
      replaceUrl(null, "", "/rooms")
      navigate((r) => ({ ...r, page: "rooms", roomId: "" }))
      toast("초대를 거절했어요. 그 호실 기록에는 접근할 수 없어요.")
    })
  }
  function detail(id: string) {
    setRepairId(id)
    go("detail")
  }
  // 점검 확인 요청: 작성자가 명시적으로 누를 때 입주 점검 전체가 확인 요청 상태가 됩니다. 상대가 없으면 초대와 함께 보냅니다.
  function requestMoveInCheck(): Promise<boolean> {
    const items = db.inspections.filter(
      (i) =>
        i.roomId === roomId &&
        i.kind === sessKind &&
        i.author === role &&
        !i.addRequest &&
        !i.removed,
    )
    if (
      CAN_INVITE &&
      roomHas("invite") &&
      room.connection === "연결 전" &&
      items.length
    ) {
      setInviteTarget({ kind: "inspection", id: items[0].id })
      open("invite")
      return Promise.resolve(true)
    }
    return commit(
      post(
        endpoints.inspectionAction(
          inspectionIdIn(room, sessKind),
          "request-confirm",
        ),
      ),
      items.length
        ? `${kindLabel(sessKind)} 점검 확인 요청 · 하자 ${items.length}개`
        : `${kindLabel(sessKind)} 점검 확인 요청 · 하자 기록 없음`,
      (d) => requestInspectionAll(d, roomId, sessKind, role),
    )
  }
  // 점검 정정·확인 행동: 점검 항목 ID로 행동 기록을 남깁니다.
  function inspectionAct(
    request: RecordRequest,
    text: string,
    update: (d: DemoState) => void,
    targetId: string,
  ) {
    return commit(
      request,
      text,
      update,
      roomId,
      undefined,
      targetId ? { kind: "inspection", id: targetId } : undefined,
    )
  }
  // 같은 곳 재발: 이전 수리 건과 그 부위로 하자 등록 창을 열어요
  function recur(prev: Repair) {
    open("repair")
    setRepairPrefill({
      recurrenceOf: prev.id,
      recurrenceTitle: prev.title,
      roomPartId: prev.roomPartId,
      zone: prev.zone,
    })
  }
  // 입주 점검 항목의 [이 하자 수리 남기기]: 입주 때 있던 하자도 같은 부위로 새 수리 건을 남겨요.
  // 점검 항목은 그날 기록으로 그대로 두고, 둘은 부위로 이어져 퇴거 점검에서 나란히 보여요(06 INSP-3b)
  function repairFromInspection(item: Inspection) {
    open("repair")
    setRepairPrefill({
      roomPartId: item.roomPartId,
      zone: item.zone,
      title: item.title,
      fromInspectionTitle: item.title,
    })
  }
  function patchRepair(
    request: RecordRequest,
    text: string,
    update: (r: Repair) => void,
  ) {
    return commit(
      request,
      `${repair!.title} · ${text}`,
      (d) => {
        update(d.repairs.find((r) => r.id === repairId)!)
        syncRepairSettlements(d, repairId, role)
      },
      roomId,
      undefined,
      { kind: "repair", id: repairId },
    )
  }
  // 점검 항목 사진의 '개인정보 이유로 가림' 정보(보이는 순서대로). wrong: 잘못 올린 사진 쪽인지
  const itemMasks = (i: Inspection, wrong?: boolean) =>
    i.photos
      .map((_, n) => n)
      .filter(
        (n) =>
          wrong === undefined || Boolean(i.wrongPhotos?.includes(n)) === wrong,
      )
      .map((n) => maskOf(i, String(n)))
  const photoContent = (p: PartPhoto) => <PartPhotoContent record={p} />

  // 입력 창: 창마다 자기 칸 상태·확인·보내기를 가진 부품이에요(features/*/…-form). App은 무엇을 열지와 끝난 뒤 이동만 정해요.
  const closeModal = () => setModal(null)
  // 호실 만들기의 내 쪽 기본값 = 마지막에 고른 쪽(S-05): 내가 만든 가장 최근 호실의 쪽
  const lastRoomSide =
    db.rooms
      .filter((r) => r.creator && r.members?.[r.creator] === accountId)
      .sort((a, b) => (a.createdAt ?? "").localeCompare(b.createdAt ?? ""))
      .at(-1)?.creator ?? "임차인"
  const endView = roomEndView(room, role)
  // 자동 마감의 7일 전 예고(KEEP-2b)부터 홈에서 바로 보여요.
  const endDueSoon =
    endView.kind === "ended" &&
    Boolean(
      endView.autocloseDueAt &&
      Date.parse(endView.autocloseDueAt) - Date.now() <= 7 * 86_400_000,
    )
  const showRoomEnd =
    endView.kind === "asked" ||
    endView.kind === "waiting" ||
    endView.kind === "still-living" ||
    endDueSoon
  const sharingAvailable =
    roomHas("stop-sharing") ||
    roomHas("resume-sharing") ||
    roomHas("reconsent-sharing")
  const roomEndCard = (
    <RoomEndCard
      view={endView}
      bare
      inlineDialog={modal === "room-end"}
      // 결과 안내는 거주 종료 창에서만 보여요(호실 화면의 한 줄 카드는 그대로)
      endsNow={modal === "room-end" ? moveOutEndsNow(room, role) : undefined}
      role={role}
      canMoveOut={roomHas("move-out")}
      canConfirm={roomHas("move-out-confirm")}
      canReject={roomHas("move-out-reject")}
      onMoveOut={() => {
        // 바로 거주 종료가 되면 확인 창을 먼저 띄워요(되돌릴 수 없어서). 판단은 lib/room-end(moveOutEndsNow)
        const direct = moveOutEndsNow(room, role)
        commit(
          post(endpoints.moveOut(roomId)),
          role === "임차인"
            ? "이사했어요 · 거주 종료"
            : direct
              ? "이사함 · 거주 종료"
              : "거주 종료 요청",
          (d) => {
            const r = d.rooms.find((r) => r.id === roomId)!
            if (direct) r.status = "거주 종료"
            else r.endRequested = true
          },
        )
      }}
      onConfirm={() =>
        commit(
          post(endpoints.moveOutAnswer(roomId, "confirm")),
          "거주 종료 요청에 맞아요 · 거주 종료",
          (d) => {
            const r = d.rooms.find((r) => r.id === roomId)!
            r.status = "거주 종료"
            r.endRequested = false
            r.endWait = undefined
          },
        )
      }
      onReject={(reason) =>
        commit(
          post(endpoints.moveOutAnswer(roomId, "reject"), {
            reason,
          }),
          `거주 종료 요청 · 아직 살고 있어요 · ${reason}`,
          (d) => {
            const r = d.rooms.find((r) => r.id === roomId)!
            r.endRequested = false
            r.endWait = undefined
          },
        )
      }
    />
  )
  const roomManagementItems = [
    ...(sharingAvailable
      ? [
          {
            key: "sharing",
            label: "기록 공유",
            onSelect: () => open("room-sharing"),
          },
        ]
      : []),
    ...(roomHas("move-out") || endView.kind !== "none"
      ? [
          {
            key: "move-out",
            label: "거주 종료",
            onSelect: () => open("room-end"),
          },
        ]
      : []),
    {
      key: "download",
      label: "기록 내려받기",
      icon: Download,
      onSelect: () => open("download"),
    },
  ]
  const forms = (
    <>
      {modal === "room-end" && hasRoomAccess && (
        <>
          <DialogHeader>
            <DialogTitle>거주 종료</DialogTitle>
          </DialogHeader>
          {roomEndCard}
        </>
      )}
      {modal === "room-sharing" && hasRoomAccess && (
        <>
          <DialogHeader>
            <DialogTitle>기록 공유</DialogTitle>
          </DialogHeader>
          <SharingButtons
            inlineDialog
            canStop={roomHas("stop-sharing")}
            canResume={roomHas("resume-sharing")}
            canReconsent={roomHas("reconsent-sharing")}
            onReconsent={async () => {
              const saved = await reconsentSharing(roomId)
              if (saved) closeModal()
              return saved
            }}
            counterpartName={role === "임차인" ? "집주인" : "세입자"}
            loadPreview={
              api.sharing ? () => api.sharing!.preview(roomId) : undefined
            }
            onStop={async () => {
              const saved = await stopSharing(roomId)
              if (saved) closeModal()
              return saved
            }}
            onResume={async (seen) => {
              const saved = await resumeSharing(roomId, seen)
              if (saved) closeModal()
              return saved
            }}
          />
        </>
      )}
      {modal === "connect" && (
        <ConnectForm
          sharedRoom={sharedRoom}
          role={role}
          account={account}
          guest={guest}
          db={db}
          myRooms={myRooms}
          act={act}
          onReject={rejectReceivedInvite}
          onCancel={closeModal}
          onConnected={(r) => {
            setModal(null)
            setGuest(false)
            replaceUrl(null, "", "/")
            navigate((x) => ({ ...x, page: "home", roomId: r.id }))
            window.scrollTo({ top: 0 })
            toast(`${r.name}에 ${sideText(role)}으로 연결했어요.`)
            if (r.id) setConnectedRoomId(r.id)
          }}
          onRejectToOwn={(own) => {
            setGuest(false)
            replaceUrl(null, "", "/")
            navigate((x) => ({ ...x, page: "connection", roomId: own.id }))
            setInviteTarget(undefined)
            setModal("invite")
          }}
        />
      )}
      {modal === "inspection" && (
        <InspectionItemForm
          kind={kind}
          room={room}
          role={role}
          commit={commit}
          onCancel={closeModal}
        />
      )}
      {modal === "repair" && (
        <RepairCreateForm
          room={room}
          accountId={accountId}
          prefill={repairPrefill}
          moveInItems={visibleInspections.filter(
            (i) => i.roomId === room.id && i.kind === "in",
          )}
          manageParts={{
            canEdit: roomHas("parts"),
            lockedReason: partsLockedReason(room),
          }}
          onCancel={closeModal}
          onCreated={(id, causeError) => {
            toast(causeError ?? "기록했어요.")
            setModal(null)
            setRepairPrefill(undefined)
            setRepairId(id)
            go("detail")
            // 호실 탭·홈의 수리 목록에도 새 건이 보이게 호실 기록을 다시 받아요(상세는 따로 받아요)
            if (accountId)
              api.records
                .loadRoom({ accountId }, room.id)
                .catch((e) => toast(errorMessage(e)))
            // 상대가 연결 전이면 등록한 뒤 알릴지 물어요(06 S-10). 초대가 아직 서버에 연결되지 않았으면 막다른 길이라 묻지 않아요
            if (
              CAN_INVITE &&
              roomHas("invite") &&
              !shareAskDeclined.current.has(room.id)
            )
              setShareAskId(id)
          }}
        />
      )}
      {modal === "account" && account && (
        <AccountPanel
          account={account}
          roomCount={accessibleRooms.length}
          invitationCount={receivedInvitations.length}
          onCancel={closeModal}
          onLogout={onLogout}
          onOpenTerms={() => {
            setModal(null)
            setTermsOpen(true)
          }}
          onUpdate={async (patch) => {
            try {
              onAccountChange(await auth.updateAccount(patch))
            } catch (e) {
              // 그사이 다른 곳에서 바뀌었으면(VERSION_CONFLICT) 내 정보를 다시 불러 보여 줘요
              if (shouldReload(e))
                auth.reload().then(onAccountChange, () => undefined)
              throw e
            }
          }}
          onChangePassword={(current, next) =>
            auth.changePassword(current, next)
          }
          // 탈퇴 전 안내(KEEP-4e). auth는 바뀌지 않아 같은 함수를 넘겨, 창이 다시 그려져도 한 번만 불러요.
          loadWithdrawPreview={auth.withdrawPreview}
          // 공유 내역(S-18, #747). 같은 함수를 넘겨 창이 다시 그려져도 한 번만 불러요
          loadSharingHistory={auth.sharingHistory}
          sharingActions={{
            loadPreview: api.sharing
              ? (id) => api.sharing!.preview(id)
              : undefined,
            stop: stopSharing,
            resume: resumeSharing,
            reconsent: reconsentSharing,
          }}
          onWithdraw={onWithdraw}
          onOpenRooms={() => {
            closeModal()
            go("rooms")
          }}
        />
      )}
      {modal === "room" && account && (
        <RoomForm
          account={account}
          initialSide={lastRoomSide}
          send={send}
          onCancel={closeModal}
          onCreated={(id) => {
            setModal(null)
            navigate((r) => ({ ...r, page: "home", roomId: id }))
            window.scrollTo({ top: 0 })
            toast(
              "호실 기록을 만들었어요. 입주 점검을 시작하거나 하자를 등록해 보세요.",
            )
            if (CAN_INVITE) setInviteAskRoomId(id)
          }}
        />
      )}
      {modal === "settlement" && (
        <SettlementItemForm
          roomId={roomId}
          settlementId={room.settlement?.id}
          role={role}
          commit={commit}
          onCancel={closeModal}
        />
      )}
      {modal === "invite" && (
        <InviteForm
          room={room}
          role={role}
          sessionPhone={sessionPhone}
          target={inviteTarget}
          commit={commit}
          toast={toast}
          onCancel={closeModal}
        />
      )}
      {modal === "reinvite" && (
        <ReinviteForm
          room={room}
          role={role}
          sessionPhone={sessionPhone}
          commit={commit}
          onCancel={closeModal}
        />
      )}
      {modal === "after" && (
        <RepairAfterForm
          repairId={repairId}
          accountId={accountId}
          onCancel={closeModal}
          onDone={() => {
            toast("기록했어요.")
            setModal(null)
            setRepairTick((t) => t + 1)
          }}
        />
      )}
      {modal === "parts" && hasRoomAccess && (
        <>
          <DialogHeader>
            <DialogTitle>우리 집 부위 목록</DialogTitle>
            <DialogDescription>
              {room.name}의 입주 점검과 하자 등록에 쓰이는 부위 목록을 관리해요.
            </DialogDescription>
          </DialogHeader>
          <RoomPartsCard
            key={room.id}
            roomId={room.id}
            canEdit={roomHas("parts")}
            lockedReason={partsLockedReason(room)}
            bare
          />
          <div className="modal-footer">
            <Button type="button" variant="outline" onClick={closeModal}>
              닫기
            </Button>
          </div>
        </>
      )}
      {modal === "download" && hasRoomAccess && (
        <>
          <DialogHeader>
            <DialogTitle>기록 내려받기</DialogTitle>
            <DialogDescription>
              {room.name}의 기록과 원본 사진을 ZIP 파일로 저장해요.
            </DialogDescription>
          </DialogHeader>
          <RoomDownload
            key={room.id}
            roomId={room.id}
            roomName={room.name}
            bare
          />
          <div className="modal-footer">
            <Button type="button" variant="outline" onClick={closeModal}>
              닫기
            </Button>
          </div>
        </>
      )}
    </>
  )

  const counterpartBadge = inRoom ? (
    <CounterpartNotice
      room={room}
      role={role}
      moneyPage={page === "repairs" || page === "money" || page === "checkout"}
      onInvite={
        CAN_INVITE && roomHas("invite")
          ? () => {
              setShareAskId("")
              setInviteAskRoomId("")
              setInviteTarget(undefined)
              open("invite")
            }
          : undefined
      }
      onReinvite={
        CAN_INVITE && roomHas("counterpart-phone")
          ? () => open("reinvite")
          : undefined
      }
    />
  ) : undefined
  // 수리 건 상세(S-12)는 pages/repair-detail-page. 링크 열람자(isGuest)에게는 돈 관련 경과와 행동 버튼을 보이지 않아요.
  const detailView = (r: Repair, isGuest = false) => (
    <RepairDetailPage
      accountId={accountId}
      refreshTick={repairTick}
      onNotify={toast}
      r={r}
      room={room}
      role={role}
      db={db}
      isGuest={isGuest}
      readOnly={readOnly}
      onBack={() => go("repairs")}
      onAction={patchRepair}
      onOpenModal={open}
      onRecur={recur}
      onOpenRepair={detail}
      canAddRepair={!isGuest && roomHas("repair-cases")}
      partPhotos={partPhotos}
      inspections={visibleInspections}
      renderPartPhoto={photoContent}
      itemMasks={itemMasks}
      moneyPrefill={
        moneyPrefill?.repairId === repairId ? moneyPrefill : undefined
      }
      onPrefillUsed={() => setMoneyPrefill(undefined)}
      initialTab={noticeTab?.repairId === repairId ? noticeTab.tab : undefined}
      onInitialTabUsed={() => setNoticeTab(undefined)}
      serverOnly={!isGuest && serverOnlyRepair}
    />
  )
  // 호실 이름은 겹칠 수 있어서 ID로 골라요
  const roomChoices = roomOptions(accessibleRooms)
  const selectRoom = (id: string) => {
    const found = db.rooms.find((r) => r.id === id)
    if (!found) return
    const nextPage = pageAfterRoomChange(page)
    if (nextPage === "inspection") setKind("in")
    else if (nextPage === "checkout") setKind("out")
    navigate((r) => ({ ...r, roomId: found.id, page: nextPage }))
    setSearch("")
    setFilter("전체")
    window.scrollTo({ top: 0 })
  }
  const showFirstSteps =
    roomHas("inspections") &&
    !sessionOf(room, "in") &&
    !repairs.length &&
    !partPhotos.length
  const subTabs =
    page !== "detail" && page !== "notifications"
      ? subTabsByGroup[activeTabOf(page)]
      : undefined
  // PC 전용 좌측 사이드바(모바일은 하단 고정 MobileTabbar 사용)
  const sideMenu = (
    <SideMenu
      page={page}
      showNav={hasRoomAccess}
      openCount={openCount}
      invitations={receivedInvitations.length}
      unread={unread}
      room={hasRoomAccess ? room : undefined}
      roomOptions={roomChoices}
      account={account}
      roleText={sideText(role)}
      onRoom={selectRoom}
      onGo={(p) => go(p)}
      onNotifications={() => go("notifications")}
      onAccount={() => open("account")}
    />
  )
  return (
    <>
      {guest ? (
        <Suspense fallback={<LoadingState label="화면을 불러오는 중이에요" />}>
          <SharePage
            account={account}
            sharedKind={sharedKind}
            sharedRoom={sharedRoom}
            onHome={() => {
              setGuest(false)
              replaceUrl(null, "", "/rooms")
              navigate((r) => ({ ...r, page: "rooms", roomId: "" }))
            }}
            onConnect={() => open("connect")}
            onRequireAuth={onRequireAuth}
          />
        </Suspense>
      ) : (
        <div className="app-shell">
          <aside className="sidebar">{sideMenu}</aside>
          <div className="main-shell">
            <AppTopbar
              roomId={hasRoomAccess ? room.id : undefined}
              roomName={hasRoomAccess ? room.name : undefined}
              roomOptions={roomChoices}
              invitations={page === "rooms" ? 0 : receivedInvitations.length}
              unread={unread}
              accountInitial={account?.name.slice(0, 1) || "나"}
              onRoom={selectRoom}
              onInvitations={() => go("rooms")}
              onNotifications={() => go("notifications")}
              onAccount={() => open("account")}
            />
            <main>
              {!hasRoomAccess && (
                <ReceivedInvitations
                  rooms={receivedInvitations}
                  accountPhone={sessionPhone}
                  onOpen={openReceivedInvite}
                />
              )}
              {!route.notFound &&
              roomsLoading &&
              page !== "rooms" &&
              page !== "notifications" ? (
                <LoadingState label="기록을 불러오는 중이에요" />
              ) : route.notFound ||
                (routeMissing &&
                  page !== "rooms" &&
                  page !== "notifications") ? (
                <NotFoundState
                  onHome={() =>
                    navigate((r) => ({
                      ...r,
                      roomId: accessibleRooms[0]?.id ?? "",
                      page: "rooms",
                    }))
                  }
                />
              ) : hasRoomAccess ? (
                <>
                  {page !== "detail" && (
                    <PageHeading
                      title={
                        page === "rooms"
                          ? `${account?.name ?? ""}님, 안녕하세요`
                          : page === "home" ||
                              page === "connection" ||
                              page === "timeline"
                            ? room.name
                            : pageTitleOf(page)
                      }
                      greeting={page === "rooms"}
                      keepIntroOnMobile={
                        page === "home" ||
                        page === "connection" ||
                        page === "timeline"
                      }
                      intro={
                        page === "home" ||
                        page === "connection" ||
                        page === "timeline"
                          ? // 호실 상세 머리말: 사는 상태 · 상대 연결 · 주소
                            [
                              statusText(room.status),
                              statusText(connectionText(room)),
                              room.address,
                            ]
                              .filter(Boolean)
                              .join(" · ")
                          : pageIntro[page]
                      }
                      action={
                        page === "rooms" ? (
                          <Button onClick={() => open("room")}>
                            <Plus />새 호실 만들기
                          </Button>
                        ) : page === "home" ||
                          page === "connection" ||
                          page === "timeline" ? (
                          <>
                            {roomHas("repair-cases") && (
                              <Button onClick={() => open("repair")}>
                                <Plus />
                                하자 등록
                              </Button>
                            )}
                            <MoreMenu
                              label="호실 관리"
                              showLabel
                              items={roomManagementItems}
                            />
                          </>
                        ) : (
                          roomHas("repair-cases") &&
                          (page === "repairs" || page === "money") && (
                            <Button onClick={() => open("repair")}>
                              <Plus />
                              하자 등록
                            </Button>
                          )
                        )
                      }
                    />
                  )}
                  {counterpartBadge && (
                    <div className="mb-4 empty:hidden">{counterpartBadge}</div>
                  )}
                  {subTabs && (
                    <SubTabs
                      items={subTabs}
                      value={page}
                      onChange={(next) => go(next)}
                    />
                  )}
                  {inRoom && room.status === "정산 완료" && (
                    <Notice className="mb-5" icon={<ShieldCheck aria-hidden />}>
                      정산 완료 · 읽기 전용으로 보관 중이에요. 정산 완료 뒤
                      1년이 지나면 삭제돼요. {TRIAL_SETTLED_NOTE}
                    </Notice>
                  )}
                  {inRoom && isPreJoin(room) && (
                    <Notice className="mb-5">
                      합류 전 기록이에요. 같은 집의 상대 기록
                      {joinedName ? `(${joinedName})` : ""}에 합류해서 이 기록은
                      읽기만 할 수 있어요.
                    </Notice>
                  )}
                  <Suspense
                    fallback={<LoadingState label="화면을 불러오는 중이에요" />}
                  >
                    {page === "home" && (
                      <HomePage
                        showFirstSteps={showFirstSteps}
                        onStartInspection={
                          roomHas("inspections")
                            ? () => go("inspection")
                            : undefined
                        }
                        role={role}
                        room={room}
                        rooms={accessibleRooms}
                        repairs={repairs}
                        events={events}
                        notices={notices}
                        answerSlot={
                          accountId && (
                            <HomeConfirmCard
                              key={room.id}
                              accountId={accountId}
                              roomId={room.id}
                              hideWhenEmpty
                              embedded
                              onStale={setStaleRepairs}
                              suspended={
                                termsOpen || Boolean(modal || connectedRoomId)
                              }
                              readOnly={readOnly}
                              responseNotices={notices.filter(
                                (n) => n.kind === "RESPONSE",
                              )}
                              onOpenNotice={openNotice}
                              onOpenRecord={openAnswerRecord}
                              recordName={answerName}
                            />
                          )
                        }
                        roomActionSlot={
                          <>
                            {showRoomEnd && modal !== "room-end" && roomEndCard}
                            {roomHas("resume-sharing") && (
                              <HomeActionRow
                                label="기록 다시 공유"
                                opensDialog
                                onClick={() => open("room-sharing")}
                              />
                            )}
                            {roomHas("reconsent-sharing") && (
                              <HomeActionRow
                                label="공유 동의 문구가 바뀌었어요"
                                opensDialog
                                onClick={() => open("room-sharing")}
                              />
                            )}
                          </>
                        }
                        staleRepairs={staleRepairs}
                        moneyLeft={moneyLeft}
                        serverMoney={repairMoney}
                        readOnly={readOnly}
                        nextStep={nextStep}
                        nextAction={nextAction}
                        sideFor={(r) => sideOf(r, accountId)}
                        onOpenRepair={detail}
                        onOpenRoom={openRoom}
                        onGo={(p) => {
                          if (p === "inspection") setKind("in")
                          go(p)
                        }}
                        onNewRepair={() => open("repair")}
                        onNewRoom={() => open("room")}
                        partsSlot={
                          hasRoomAccess && (
                            <RoomPartsCard
                              key={room.id}
                              roomId={room.id}
                              canEdit={roomHas("parts")}
                              lockedReason={partsLockedReason(room)}
                            />
                          )
                        }
                        moneyLineOf={moneyLineOf}
                        moneyNotice={(line) => (
                          <NotReady ready={READY.payments()}>
                            <HomeMoneyNotice
                              line={line}
                              // 공유를 그만둔 본인은 그 시각까지 보기만 해요(서버 목록 asOf). 기록하러 가는 버튼을 숨겨요
                              readOnly={
                                readOnly ||
                                Boolean(db.repairListAsOf?.[room.id])
                              }
                              onRecord={(from, to, amount) => {
                                setMoneyPrefill({
                                  repairId: line.repairCaseId,
                                  from,
                                  to,
                                  amount,
                                })
                                detail(line.repairCaseId)
                              }}
                            />
                          </NotReady>
                        )}
                      />
                    )}
                    {page === "rooms" && (
                      <div className="space-y-4">
                        {(accountId || receivedInvitations.length > 0) && (
                          <div className="flex flex-col gap-2.5 empty:hidden">
                            {accountId && (
                              <HomeConfirmCard
                                accountId={accountId}
                                hideWhenEmpty
                                compact
                                onStale={setStaleRepairs}
                                suspended={
                                  termsOpen || Boolean(modal || connectedRoomId)
                                }
                                responseNotices={notices.filter(
                                  (n) => n.kind === "RESPONSE",
                                )}
                                onOpenNotice={openNotice}
                                onOpenRecord={openAnswerRecord}
                                recordName={answerName}
                              />
                            )}
                            <ReceivedInvitations
                              compact
                              className=""
                              rooms={receivedInvitations}
                              accountPhone={sessionPhone}
                              onOpen={openReceivedInvite}
                            />
                          </div>
                        )}
                        <RoomsPage
                          db={db}
                          roomId={roomId}
                          accountId={accountId}
                          accessibleRooms={accessibleRooms}
                          nextStep={nextStep}
                          onOpenRoom={openRoom}
                        />
                      </div>
                    )}
                    {(page === "repairs" || page === "money") && (
                      <RepairsPage
                        role={role}
                        alone={isAlone(room)}
                        repairs={repairs}
                        moneyLeft={moneyLeft}
                        money={repairMoney}
                        openCount={openCount}
                        filter={filter}
                        setFilter={setFilter}
                        search={search}
                        setSearch={setSearch}
                        tabCount={tabCount}
                        detail={detail}
                        events={events}
                        asOf={db.repairListAsOf?.[room.id]}
                      />
                    )}
                    {page === "detail" && repair && detailView(repair)}
                    {(page === "inspection" || page === "checkout") && (
                      // 내가 보낸 점검 확인 요청의 통지 상태(06 4-9, #736). 점검을 다시 받을 때(행동 뒤) 같이 다시 읽어요.
                      // 링크로 보는 사람은 이 화면이 아니라 SharePage를 봐요
                      <SentRequestsProvider
                        roomId={room.id}
                        enabled={!guest && Boolean(accountId)}
                        refreshKey={session}
                      >
                        <InspectionPage
                          page={page}
                          room={room}
                          roomId={roomId}
                          role={role}
                          db={db}
                          readOnly={readOnly}
                          session={session}
                          moveIn={moveIn}
                          sessKind={sessKind}
                          moveInMine={moveInMine}
                          inspectionLocked={inspectionLocked}
                          needMoveInDate={needMoveInDate}
                          partPhotos={partPhotos}
                          visibleInspections={visibleInspections}
                          inspectionItems={inspectionItems}
                          repairs={repairs}
                          settlements={settlements}
                          commit={commit}
                          toast={toast}
                          open={open}
                          setKind={setKind}
                          detail={detail}
                          requestMoveInCheck={requestMoveInCheck}
                          inspectionAct={inspectionAct}
                          itemMasks={itemMasks}
                          photoContent={photoContent}
                          onRepairFrom={repairFromInspection}
                          settlementLoadFailed={settlementLoadFailed === roomId}
                          onRetrySettlement={() => {
                            setSettlementLoadFailed(undefined)
                            setSettlementLoadTick((tick) => tick + 1)
                          }}
                        />
                      </SentRequestsProvider>
                    )}
                    {page === "connection" && (
                      <ConnectionPage
                        room={room}
                        role={role}
                        readOnly={readOnly}
                        sessionPhone={sessionPhone}
                        roomHas={roomHas}
                        open={open}
                      />
                    )}
                    {page === "timeline" && (
                      <TimelinePage
                        events={events}
                        asOf={db.timelineAsOf?.[room.id]}
                      />
                    )}
                    {page === "notifications" && (
                      <NotificationsPage
                        accountId={accountId ?? ""}
                        rooms={db.rooms}
                        version={db.notices}
                        visible={canSeeNotice}
                        // 읽음을 보낸 뒤 배지·홈도 서버 값으로 맞춰요(HTTP는 다시 받아야 바뀜, 목업은 이미 바뀜)
                        onRead={() =>
                          api.records
                            .load({ accountId: accountId ?? "" })
                            .catch(() => {})
                        }
                        onOpen={openNotice}
                        recordName={noticeName}
                        resume={{
                          // 같은 함수를 넘겨 다시 그려져도 알림이 바뀔 때만 다시 받아요
                          load: auth.sharingHistory,
                          actions: {
                            loadPreview: api.sharing
                              ? (id) => api.sharing!.preview(id)
                              : undefined,
                            stop: stopSharing,
                            resume: resumeSharing,
                            reconsent: reconsentSharing,
                          },
                        }}
                      />
                    )}
                  </Suspense>
                </>
              ) : !routeRoom ? (
                <Welcome
                  name={account?.name ?? ""}
                  invitations={receivedInvitations.length}
                  onCreate={() => open("room")}
                />
              ) : (
                <Panel title="호실 연결이 필요해요">
                  <p>
                    이 계정은 아직 해당 호실에 연결되지 않았어요. 초대만으로는
                    전체 기록을 볼 수 없습니다.
                  </p>
                  {room.connection === "초대됨" &&
                    !canReceiveInvitation(room, role, sessionPhone) && (
                      <p className="muted">
                        이 계정의 인증 번호로 받은 초대가 아니에요. 초대받은
                        번호로 가입한 계정에서 연결을 수락할 수 있어요.
                      </p>
                    )}
                  {room.connection === "거절됨" && (
                    <Notice>
                      거절됨 · 초대한 상대가 번호를 확인하고 다시 초대해야
                      연결할 수 있어요.
                    </Notice>
                  )}
                  <div className="actions mt-4">
                    {canReceiveInvitation(room, role, sessionPhone) && (
                      <Button
                        onClick={() => {
                          setInviteRoomId(room.id)
                          if (isSettlementInvitation(room)) {
                            setSharedKind("settlement")
                            setGuest(true)
                            return
                          }
                          void act(
                            noRequest(
                              "받은 초대 열람(GET /api/invitations 때 서버가 남겨요)",
                            ),
                            "링크 열람",
                            (d) => recordLinkView(d, room.id),
                            true,
                            room.id,
                            true,
                          )
                          setSharedKind("invite")
                          setGuest(true)
                        }}
                      >
                        공유받은 기록 보기
                      </Button>
                    )}
                    {accessibleRooms.length > 0 && (
                      <Button
                        variant="outline"
                        onClick={() =>
                          navigate((r) => ({
                            ...r,
                            roomId: accessibleRooms[0].id,
                            page: "rooms",
                          }))
                        }
                      >
                        내 호실 목록 보기
                      </Button>
                    )}
                    <Button variant="outline" onClick={() => open("room")}>
                      새 호실 만들기
                    </Button>
                  </div>
                </Panel>
              )}
            </main>
          </div>
          {hasRoomAccess && (
            <MobileTabbar
              page={page}
              openRepairCount={openCount}
              invitations={receivedInvitations.length}
              onGo={(p) => go(p)}
            />
          )}
        </div>
      )}
      <Dialog
        open={modal !== null}
        onOpenChange={(v) => {
          if (!v) setModal(null)
        }}
      >
        <DialogContent
          className={`app-dialog sm:max-w-lg ${modal === "parts" ? "max-h-[85dvh] overflow-y-auto" : ""}`}
        >
          <Suspense
            fallback={<LoadingState label="화면을 불러오는 중이에요" />}
          >
            {forms}
          </Suspense>
        </DialogContent>
      </Dialog>
      <Dialog
        open={!!shareAskId && !modal}
        onOpenChange={(o) => {
          if (!o) declineShareAsk()
        }}
      >
        <DialogContent className="app-dialog max-w-[420px]">
          <DialogHeader>
            <DialogTitle>{`${withObject(sideName(other(role)))} 호실에 초대할까요?`}</DialogTitle>
            <DialogDescription>
              초대를 수락하면 상대가 이 호실 기록을 함께 볼 수 있어요.
            </DialogDescription>
          </DialogHeader>
          {/* 공유 동의는 사용자가 스스로 고르게 기본 선택을 두지 않아요(06 CONS-2a). 두 버튼은 같은 크기예요 */}
          <div className="actions mt-2 [&>[data-slot=button]]:flex-1">
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setInviteTarget(undefined)
                setShareAskId("")
                open("invite")
              }}
            >
              상대 초대하기
            </Button>
            <Button type="button" variant="outline" onClick={declineShareAsk}>
              나중에
            </Button>
          </div>
        </DialogContent>
      </Dialog>
      <Dialog
        open={
          !!inviteAskRoomId &&
          room.id === inviteAskRoomId &&
          roomHas("invite") &&
          !modal
        }
        onOpenChange={(o) => {
          if (!o) setInviteAskRoomId("")
        }}
      >
        <DialogContent className="app-dialog max-w-[420px]">
          <DialogHeader>
            <DialogTitle>{`${withObject(sideName(other(role)))} 지금 초대할까요?`}</DialogTitle>
            <DialogDescription>
              {room.phone
                ? `호실을 만들 때 넣은 번호는 저장만 했어요. 초대하면 ${room.phone}로 문자가 가요.`
                : `초대하면 ${withSubject(sideName(other(role)))} 이 호실 기록을 함께 보고 답할 수 있어요.`}
              {" 나중에 [상대 연결]에서 초대해도 돼요."}
            </DialogDescription>
          </DialogHeader>
          {/* 공유 동의는 사용자가 스스로 고르게 기본 선택을 두지 않아요(06 CONS-2a). 두 버튼은 같은 크기예요 */}
          <div className="actions mt-2 [&>[data-slot=button]]:flex-1">
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setInviteTarget(undefined)
                setInviteAskRoomId("")
                open("invite")
              }}
            >
              지금 초대하기
            </Button>
            <Button
              type="button"
              variant="outline"
              onClick={() => setInviteAskRoomId("")}
            >
              나중에
            </Button>
          </div>
        </DialogContent>
      </Dialog>
      {/* 연결할 때마다 새로 그려 앞 연결에서 읽은 목록을 쓰지 않아요. 약관 다시 확인 창이 떠 있으면 가려진 채 열람이
          적히지 않게 그 창이 닫힌 뒤에 읽고 보여요(#756 리뷰) */}
      {accountId && connectedRoomId && (
        <RequestsShownDialog
          accountId={accountId}
          roomId={termsOpen ? undefined : connectedRoomId}
          description="이 호실에서 내가 확인할 것이에요."
          onClose={closeConnectedRequests}
          onOpenCard={openAnswerRecord}
        />
      )}
      {accountId && resumedRoomId && (
        <RequestsShownDialog
          accountId={accountId}
          roomId={termsOpen ? undefined : resumedRoomId}
          description="다시 공유했어요. 이 호실에서 내가 확인할 것이에요."
          onClose={closeResumedRequests}
          onOpenCard={openAnswerRecord}
        />
      )}
      {account && (
        <TermsReconfirmDialog
          open={termsOpen}
          pending={account.pendingAcknowledgements}
          onClose={() => setTermsOpen(false)}
          onAcknowledge={async (items) =>
            onAccountChange(await auth.acknowledge(items))
          }
          onReload={async () => onAccountChange(await auth.reload())}
          onDone={(message) => {
            setTermsOpen(false)
            toast(message)
          }}
        />
      )}
      <Dialog
        open={Boolean(pending)}
        onOpenChange={(v) => {
          if (!v && !confirming) setPending(null)
        }}
      >
        <DialogContent>
          <DialogHeader>
            <DialogTitle>기록을 남길까요?</DialogTitle>
            <DialogDescription>{pending?.text}</DialogDescription>
          </DialogHeader>
          <p className="muted">
            {pending && /거주 종료$/.test(pending.text)
              ? "거주 종료로 바뀌면 퇴거 점검과 정산을 진행할 수 있어요."
              : "정산이 끝나면 모든 기록은 읽기만 할 수 있어요."}
          </p>
          <div className="actions">
            <Button
              variant="outline"
              disabled={confirming}
              onClick={() => setPending(null)}
            >
              취소
            </Button>
            <Button
              disabled={confirming}
              onClick={async () => {
                if (!pending) return
                setConfirming(true)
                try {
                  if (await pending.confirm()) {
                    setPending(null)
                    if (modal === "room-end") setModal(null)
                    toast("기록했어요.")
                  }
                } finally {
                  setConfirming(false)
                }
              }}
            >
              {confirming ? "기록하는 중" : "확인하고 기록"}
            </Button>
          </div>
        </DialogContent>
      </Dialog>
      <Toast
        message={message}
        onClose={() => {
          window.clearTimeout(toastTimerRef.current)
          setMessage("")
        }}
      />
    </>
  )
}
