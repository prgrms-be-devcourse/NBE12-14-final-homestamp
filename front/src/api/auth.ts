import { API_BASE_URL } from "@/config"
import { normalizePhone } from "@/lib/phone"
import { ApiError } from "./errors"
import { endpoints } from "./endpoints"
import { createHttpClient, type HttpRequest } from "./http-client"

/* ── 로그인 세션: 액세스 토큰과 재발급 ──
   액세스 토큰은 메모리에만 둡니다(04 4-1: 리프레시는 HttpOnly 쿠키). 계정 요청(createHttpAuth)과
   기록 요청(createHttpApi)이 같은 세션의 request를 써서, 401이면 함께 하나의 재발급을 기다려요(04 4-1 "동시 재발급").
   로그인 세션마다 번호를 붙여요. 로그인·로그아웃·세션 끝(token.set·end)마다 번호가 바뀌고, 재발급은 같은 세션이라 그대로예요.
   요청의 재시도와 재발급 결과는 시작한 세션이 아직 지금 세션일 때만 적용해, 로그아웃·계정 전환 전후의
   요청·토큰이 섞이지 않게 해요(#331 리뷰). */
const isUnauthorized = (e: unknown) => e instanceof ApiError && e.status === 401
export interface Session {
  request: HttpRequest
  // set은 새 로그인 세션을 시작해요(로그인한 토큰, 또는 로그아웃의 undefined)
  token: { get: () => string | undefined; set: (t?: string) => void }
  // 재발급(ACC-2). 같은 세션에서 겹쳐 불러도 서버로는 한 번만 보내요(리프레시 토큰은 한 번 쓰면 바뀌어요).
  // 기다리는 사이 세션이 바뀌면 받은 토큰은 버려요.
  refresh(): Promise<void>
  // 쓰던 세션이 끝났을 때 알려요: 재발급이 LOGIN_REQUIRED·REFRESH_REUSED이거나,
  // 재발급한 토큰으로 다시 보낸 요청도 LOGIN_REQUIRED일 때. 돌려준 함수로 그만 들어요.
  onEnd(listener: (e: ApiError) => void): () => void
  // 바뀐 약관을 확인하기 전이라 상태를 바꾸는 요청이 403 TERMS_UPDATE_REQUIRED로 거절됐을 때 알려요(CONS-4a).
  // 그 요청은 오류로 끝나고 다시 보내지 않아요. 돌려준 함수로 그만 들어요.
  onTermsRequired(listener: (e: ApiError) => void): () => void
}
export function createSession(baseUrl: string): Session {
  let accessToken: string | undefined
  let current = 0
  // 진행 중인 재발급과 그것을 시작한 세션
  let refreshing: { session: number; done: Promise<void> } | undefined
  const listeners = new Set<(e: ApiError) => void>()
  const termsListeners = new Set<(e: ApiError) => void>()
  const token = {
    get: () => accessToken,
    set: (t?: string) => {
      current++
      accessToken = t
    },
  }
  // 그 세션이 아직 지금 세션일 때만 끝내요(이미 로그아웃·다른 계정으로 바뀌었으면 건드리지 않아요).
  // 토큰을 지우고, 로그인한 채 쓰다가 끝났을 때만 알려요(새로고침 뒤 처음 복원할 때는 원래 로그인 전이에요).
  // 동시 요청이 함께 끝내도 첫 번째가 세션을 바꿔서 한 번만 알려요.
  const end = (e: ApiError, session: number) => {
    if (session !== current) return
    const had = accessToken !== undefined
    token.set(undefined)
    if (had) listeners.forEach((l) => l(e))
  }
  const refresh = () => {
    if (refreshing?.session === current) return refreshing.done
    const session = current
    const done = (async () => {
      try {
        const r = await request<{ accessToken: string }>(
          "POST",
          endpoints.refresh,
          { idempotent: false },
        )
        // 기다리는 사이 로그아웃·다른 계정 로그인이 있었으면 이전 세션의 토큰이라 버려요
        if (session === current) accessToken = r.accessToken
      } catch (e) {
        // 쿠키가 없거나 폐기됐으면 이미 끝난 세션이라 토큰을 지워요. 연결 오류·서버 오류는 토큰을 남겨 다시 시도할 수 있게 해요.
        if (isUnauthorized(e)) end(e as ApiError, session)
        throw e
      } finally {
        if (refreshing?.session === session) refreshing = undefined
      }
    })()
    refreshing = { session, done }
    return done
  }
  const request = createHttpClient({
    baseUrl,
    getToken: token.get,
    getSession: () => current,
    refresh,
    endSession: end,
    // 그 요청을 보낸 세션이 아직 지금 세션일 때만 알려요(로그아웃·계정 전환 뒤 늦게 온 거절로 확인 화면을 열지 않게)
    termsRequired: (e, session) => {
      if (session === current) termsListeners.forEach((l) => l(e))
    },
  })
  return {
    request,
    token,
    refresh,
    onEnd(listener) {
      listeners.add(listener)
      return () => void listeners.delete(listener)
    },
    onTermsRequired(listener) {
      termsListeners.add(listener)
      return () => void termsListeners.delete(listener)
    },
  }
}
// 앱 전체가 쓰는 세션
export const session = createSession(API_BASE_URL)
export function createAuth(): AuthApi {
  return createHttpAuth(session)
}

// 계정·인증(명세 4-1, S-01·S-02). 화면은 이 모양만 씁니다.
export interface Account {
  id: string
  email: string
  name: string
  phone: string
  // 문자 받기(06 4-1 smsEnabled, ACC-6). 꺼도 서비스 안 알림은 받아요(03 K)
  smsEnabled: boolean
  // 다시 확인해야 할 문구(06 4-1 GET /api/me, CONS-4). 비어 있지 않으면 로그인 뒤 확인 화면을 먼저 띄워요
  pendingAcknowledgements: PendingAcknowledgement[]
}
// 확인 항목 종류(05 member_acknowledgement.kind). 처리방침은 확인 대상이 아니에요(CONS-1a)
export type AcknowledgementKind =
  "AGE_14_CONFIRMED" | "TERMS_AGREED" | "PRIVACY_NOTICE_ACK"
// 서버가 준 판 그대로 다시 확인에 보내요(화면이 판을 만들지 않아요)
export interface PendingAcknowledgement {
  kind: AcknowledgementKind
  textVersion: string
}
export interface PhoneVerification {
  verificationId: string
  expiresAt: string
  delivered: boolean
}
// 휴대폰 인증 목적(06 4-1 purpose). 화면이 쓰는 것은 가입과 비밀번호 재설정이에요(아이디 찾기·번호 변경은 아직 화면이 없어요)
export type VerificationPurpose = "SIGNUP" | "RESET"
// 내 정보 수정(06 4-1 POST /api/me): 보낸 칸만 바뀌어요
export interface AccountPatch {
  name?: string
  smsEnabled?: boolean
}
// 탈퇴 전 안내(06 KEEP-4e, 4-1 GET /api/me/withdraw-preview, #461).
// 호실은 한 칸에만 세요: 혼자 쓴 기록(soloRooms) → 상대도 탈퇴(deletedOnBothWithdrawn) → 공동 기록(sharedRooms).
// counterparts는 sharedRooms의 상대 회원 수(같은 사람은 한 번), openRepairs는 sharedRooms 중 정산 완료가 아닌
// 호실에서 내가 볼 수 있는 미완료 수리 건 수예요.
export interface WithdrawPreview {
  sharedRooms: number
  counterparts: number
  soloRooms: number
  deletedOnBothWithdrawn: number
  openRepairs: number
  // sharedRooms에서 내가 지금 공유를 그만둔 뒤 남겨 탈퇴하면 지워지는 기록 수(KEEP-4g, #314 7311473259·7313832422).
  // 이전 서버는 보내지 않아요
  unseenRecords?: number
  // sharedRooms에서 상대가 지금 공유를 그만둔 동안 내가 남겨, 탈퇴하면 함께 만든 기록으로 남고 상대에게 보이는 기록 수(KEEP-4h)
  revealedRecords?: number
}
// 설정 공유 내역(06 4-2 GET /api/me/sharing, S-18, CONS-2·3, #747). 내가 공유 동의를 남긴 호실마다
// 내가 남긴 동의·그만두기·다시 공유 이력이에요. 상대가 공유를 그만둔 것은 counterpartStatus로만 와요.
// [공유 그만두기]·[다시 공유하기]는 availableActions로 그려요(#314). 그만둔 결과는 알림함의 결과 알림(SHARING_STOPPED)이 보여 줘요
export type SharingEventType =
  "SHARE_CONSENT" | "STOP_SHARING" | "RESUME_SHARING"
export interface SharingEvent {
  type: SharingEventType
  at: string
  // 공유 동의 문구 판. SHARE_CONSENT에만 있어요
  consentVersion: string | null
}
export interface SharingRoom {
  roomId: string
  alias: string
  region: { code: string; sido: string; sigungu: string | null; dong: string }
  roomStatus: "LIVING" | "ENDED" | "SETTLED"
  mySide: "TENANT" | "LANDLORD"
  myStatus: string
  counterpartStatus: string
  // 합류 전 기록(쓴 사람만 읽어요)
  joinedAway: boolean
  // 내가 지금 공유를 그만둔 시각
  sharingStoppedAt: string | null
  history: SharingEvent[]
  // 지금 누를 수 있는 공유 행동(stop-sharing·resume-sharing·reconsent-sharing). 호실 상세와 같은 판단이에요(#314, CONS-2c)
  availableActions?: string[]
}
export interface SignupInput {
  email: string
  password: string
  name: string
  phoneToken: string
  // CONS-1: 확인 기록 세 줄(AGE_14_CONFIRMED·TERMS_AGREED·PRIVACY_NOTICE_ACK)
  agreements: { age14: boolean; terms: boolean; privacyNotice: boolean }
}
export interface AuthApi {
  requestPhoneCode(
    phone: string,
    purpose?: VerificationPurpose,
  ): Promise<PhoneVerification>
  verifyPhoneCode(
    verificationId: string,
    code: string,
  ): Promise<{ phoneToken: string }>
  signup(input: SignupInput): Promise<Account>
  login(email: string, password: string): Promise<Account>
  // 새로고침 뒤 로그인 유지: 리프레시 쿠키로 다시 받은 토큰으로 내 정보를 불러와요.
  // 로그인 전이면(401) null. 연결 오류·서버 오류는 로그아웃으로 보지 않고 그대로 던져 화면이 다시 시도하게 해요.
  restore(): Promise<Account | null>
  logout(): Promise<void>
  getToken(): string | undefined
  // 쓰던 세션이 끝났을 때(토큰 만료 뒤 재발급도 실패) 알려요. 화면은 로그인으로 보내요. 돌려준 함수로 그만 들어요.
  onSessionEnd(listener: (e: Error) => void): () => void
  // 내 정보를 다시 불러와요(다시 확인할 문구가 바뀌었을 수 있을 때)
  reload(): Promise<Account>
  // 바뀐 문구 다시 확인(06 4-1 POST /api/me/agreements, CONS-4). 서버가 준 판 그대로 보내고 바뀐 내 정보를 받아요.
  // 그사이 판이 바뀌었으면 VERSION_CONFLICT라 화면이 reload로 다시 불러와요
  acknowledge(items: PendingAcknowledgement[]): Promise<Account>
  // 상태를 바꾸는 요청이 403 TERMS_UPDATE_REQUIRED로 거절됐을 때 알려요. 화면은 확인 화면을 열어요(CONS-4a)
  onTermsRequired(listener: (e: Error) => void): () => void
  // 이름·문자 설정 바꾸기(06 4-1 POST /api/me, ACC-4·6). 바뀐 내 정보를 받아요.
  // 바뀐 약관을 확인하기 전에는 문자 끄기만 되고, 이름 바꾸기·문자 켜기는 TERMS_UPDATE_REQUIRED예요(CONS-4b)
  updateAccount(patch: AccountPatch): Promise<Account>
  // 비밀번호 변경(06 4-1 POST /api/me/password, ACC-4a). 지금 기기는 로그인이 그대로고 다른 기기는 로그아웃돼요
  changePassword(currentPassword: string, newPassword: string): Promise<void>
  // 비밀번호 재설정(06 4-1 POST /api/auth/reset-password, ACC-5b). RESET 인증 표로 부르고 모든 기기가 로그아웃돼요.
  // 그 번호를 인증한 회원이 없어도 가입 여부를 따로 알리지 않고 CODE_EXPIRED예요(ACC-5c)
  resetPassword(phoneToken: string, newPassword: string): Promise<void>
  // 탈퇴(06 4-1 POST /api/me/withdraw, KEEP-4c). 비밀번호를 다시 받아 보내고, 성공하면 모든 기기 토큰이 폐기돼
  // 이 기기의 토큰도 지워요. 틀리면 PASSWORD_MISMATCH, 같은 회원의 연결이 계속 끼어들면 VERSION_CONFLICT예요
  withdraw(password: string): Promise<void>
  // 탈퇴 전 안내(06 4-1 GET /api/me/withdraw-preview, KEEP-4e). 읽기만 하고 행동을 남기지 않아요.
  // 화면은 이 안내를 불러온 뒤에만 [탈퇴하기]를 열어요
  withdrawPreview(): Promise<WithdrawPreview>
  // 설정 공유 내역(06 4-2 GET /api/me/sharing, #747). 읽기만 하고, 커서가 끝날 때까지 모두 받아 새 호실부터 줘요
  sharingHistory(): Promise<SharingRoom[]>
}

// 06 0-1 password.rule: 8자 이상, 영문·숫자 포함, UTF-8 72바이트 이하(해시가 받는 최대 길이, 한글은 한 글자에 3바이트)
export const PASSWORD_RULE =
  "8자 이상, 영문과 숫자를 함께 써 주세요. 72바이트(한글은 한 글자에 3바이트)까지 쓸 수 있어요."
export const PASSWORD_MAX_BYTES = 72
// 입력 칸 아래 안내: 72바이트는 한글 24자라 거의 닿지 않아 안내에서는 빼고, 넘었을 때 오류에서만 PASSWORD_RULE로 알려요
export const PASSWORD_HINT = "8자 이상, 영문과 숫자를 함께 써 주세요."
// 공유 내역 한 쪽의 최대 크기(06 4-2, size 1~100)
export const SHARING_PAGE_SIZE = 100
// 이름 규칙(06 4-1 POST /api/me displayName: 비어 있지 않고 50자 이하, 05 member.display_name)
export const NAME_MAX = 50
export const NAME_RULE = `이름은 1~${NAME_MAX}자로 넣어 주세요.`
export const validPassword = (p: string) =>
  p.length >= 8 &&
  /[A-Za-z]/.test(p) &&
  /\d/.test(p) &&
  new TextEncoder().encode(p).length <= PASSWORD_MAX_BYTES
// 06 0-1 휴대폰 인증 설정값(verify.*)
export const VERIFY_CODE_TTL_MS = 5 * 60_000
export const VERIFY_RESEND_INTERVAL_S = 60
export const VERIFY_DAILY_PER_PHONE = 5
export const VERIFY_ATTEMPTS_MAX = 5
// 06 0-1 password.check.daily.member: 비밀번호 바꾸기·탈퇴의 지금 비밀번호 확인을 합쳐 하루에 이만큼(맞았든 틀렸든 셈, #269)
export const PASSWORD_CHECK_DAILY_MEMBER = 10
// 가입 확인 항목의 문구 판(06 4-1 ageTextVersion·termsTextVersion·privacyNoticeTextVersion).
// 서버 terms.version.*과 정확히 같은 문자열이어야 해요. 다르면 가입이 VERSION_CONFLICT로 거절돼요(#208, CONS-4).
// 개인정보 처리 안내는 교육용 체험 환경 줄을 더해 2026-12-07 판이에요(v0.6, decisions 2026-12-07). 서버와 같은 릴리스에서 바꿔요
export const ACK_TEXT_VERSIONS = {
  age14: "v1",
  terms: "v1",
  privacyNotice: "2026-12-07",
} as const
// 가입은 끝났는데 이어서 한 로그인이 실패했을 때(연결 오류·429 등). 인증 표는 이미 쓰여서 다시 가입하면
// CODE_EXPIRED·EMAIL_TAKEN에 막히므로, 화면은 이 오류를 받으면 가입을 되풀이하지 않고 로그인으로 보내요.
export const SIGNED_UP_LOGIN_FAILED_MESSAGE =
  "가입은 끝났어요. 가입한 이메일로 로그인해 주세요."
export class SignedUpLoginError extends Error {
  readonly email: string
  constructor(email: string, options?: ErrorOptions) {
    super(SIGNED_UP_LOGIN_FAILED_MESSAGE, options)
    this.name = "SignedUpLoginError"
    this.email = email
  }
}
// 06 4-10 화면 문구
export const CODE_REPLACED_MESSAGE =
  "새 인증번호를 보냈어요. 가장 최근 문자의 번호를 넣어 주세요. 다른 기기에서 받았다면 그 기기에서 넣어 주세요"
export const DAILY_LIMIT_MESSAGE =
  "오늘은 더 받을 수 없어요. 내일 다시 해 주세요"
export const SMS_SEND_FAILED_MESSAGE =
  "문자를 보내지 못했어요. 잠시 뒤 다시 받아 주세요"

/* ── 백엔드 연결 ── */
// GET /api/me 응답(06 4-1)
interface MeResponse {
  id: string
  email: string
  displayName: string
  phone: string | null
  smsEnabled: boolean
  pendingAcknowledgements: PendingAcknowledgement[]
}
export function createHttpAuth({
  request,
  token,
  refresh,
  onEnd,
  onTermsRequired,
}: Session): AuthApi {
  // 내 정보(06 4-1 GET /api/me). 서버의 displayName을 화면의 name으로 바꿔요.
  // phone은 다른 계정이 같은 번호를 인증하면(ACC-3a) null이라, 화면이 "번호 없음"으로 쓰는 ""로 바꿔요.
  const toAccount = (r: MeResponse): Account => ({
    id: r.id,
    email: r.email,
    name: r.displayName,
    phone: r.phone ?? "",
    smsEnabled: r.smsEnabled,
    pendingAcknowledgements: r.pendingAcknowledgements ?? [],
  })
  const me = async (): Promise<Account> =>
    toAccount(await request<MeResponse>("GET", endpoints.me))
  // 로그아웃: 서버가 액세스 토큰에 담긴 토큰 묶음을 폐기하고 리프레시 쿠키를 지워요.
  const revoke = () =>
    request<void>("POST", endpoints.logout, { idempotent: false })
  // 개발 모드(StrictMode)처럼 restore가 겹쳐 불려도 재발급·내 정보는 한 번만 보내요.
  let restoring: Promise<Account | null> | undefined
  return {
    getToken: token.get,
    onSessionEnd: onEnd,
    onTermsRequired,
    reload: me,
    // 다시 확인(06 4-1): 행동 기록이 아니라 Idempotency-Key를 보내지 않아요(06 4-0). 200 + 내 정보
    async acknowledge(items) {
      const r = await request<MeResponse>("POST", endpoints.agreements, {
        body: {
          acknowledgements: items.map(({ kind, textVersion }) => ({
            kind,
            textVersion,
          })),
        },
        idempotent: false,
      })
      return toAccount(r)
    },
    // 내 정보 수정(06 4-1): 보낸 칸만 바뀌어요. 행동 기록이 아니라 Idempotency-Key를 보내지 않아요(06 4-0)
    async updateAccount(patch) {
      const body: { displayName?: string; smsEnabled?: boolean } = {}
      if (patch.name !== undefined) body.displayName = patch.name.trim()
      if (patch.smsEnabled !== undefined) body.smsEnabled = patch.smsEnabled
      return toAccount(
        await request<MeResponse>("POST", endpoints.me, {
          body,
          idempotent: false,
        }),
      )
    },
    // 비밀번호 변경·재설정(06 4-1): 204. 행동 기록이 아니라 Idempotency-Key를 보내지 않아요
    async changePassword(currentPassword, newPassword) {
      await request<void>("POST", endpoints.password, {
        body: { currentPassword, newPassword },
        idempotent: false,
      })
    },
    async resetPassword(phoneToken, newPassword) {
      await request<void>("POST", endpoints.resetPassword, {
        body: { verificationTicket: phoneToken, newPassword },
        idempotent: false,
      })
    },
    // 탈퇴(06 4-1): 204. 행동 기록이 아니라 Idempotency-Key를 보내지 않아요(06 4-0).
    // 서버가 모든 기기 토큰을 폐기해서, 성공하면 로그아웃처럼 이 기기의 토큰을 지워요
    async withdraw(password) {
      await request<void>("POST", endpoints.withdraw, {
        body: { password },
        idempotent: false,
      })
      token.set(undefined)
    },
    // 탈퇴 전 안내(06 4-1): 200 + 호실 수·진행 중인 수리 건 수. 읽기라 Idempotency-Key가 없어요
    withdrawPreview: () =>
      request<WithdrawPreview>("GET", endpoints.withdrawPreview),
    // 공유 내역(06 4-2): 한 쪽 최대 크기로 nextCursor가 없을 때까지 받아요. 읽기라 Idempotency-Key가 없어요
    async sharingHistory() {
      const items: SharingRoom[] = []
      const seen = new Set<string>()
      let cursor: string | null = null
      do {
        const page: { items: SharingRoom[]; nextCursor: string | null } =
          await request(
            "GET",
            endpoints.sharingPage(SHARING_PAGE_SIZE, cursor ?? undefined),
          )
        items.push(...page.items)
        cursor = page.nextCursor
        // 같은 커서가 다시 오면(서버 오류) 끝없이 받지 않고 멈춰요
        if (cursor && seen.has(cursor))
          throw new Error("공유 내역을 끝까지 받지 못했어요.")
        if (cursor) seen.add(cursor)
      } while (cursor)
      return items
    },
    // 인증 문자(06 4-1): 서버는 201 + 인증 ID(id)만 줘요. 만료 시각은 받은 때부터 verify.code.ttl(5분)로 계산해요.
    // 가입·인증 문자는 행동 기록을 남기지 않아 Idempotency-Key를 보내지 않아요(06 4-0).
    async requestPhoneCode(phone, purpose = "SIGNUP") {
      const r = await request<{ id: string }>(
        "POST",
        endpoints.phoneVerifications,
        {
          body: { phone: normalizePhone(phone), purpose },
          idempotent: false,
        },
      )
      return {
        verificationId: r.id,
        expiresAt: new Date(Date.now() + VERIFY_CODE_TTL_MS).toISOString(),
        delivered: true,
      }
    },
    // 인증번호 확인: 서버의 인증 표(ticket)를 화면의 phoneToken으로 넘겨요
    async verifyPhoneCode(vid, code) {
      const r = await request<{ ticket: string; expiresAt: string }>(
        "POST",
        endpoints.verifyPhone(vid),
        { body: { code: code.trim() }, idempotent: false },
      )
      return { phoneToken: r.ticket }
    },
    // 가입(06 4-1): 201 + 회원 ID만 오고 로그인은 되지 않아서, 같은 이메일·비밀번호로 이어서 로그인해요
    async signup(input) {
      const email = input.email.trim()
      await request<{ id: string }>("POST", endpoints.signup, {
        body: {
          email,
          password: input.password,
          displayName: input.name.trim(),
          verificationTicket: input.phoneToken,
          ageConfirmed: input.agreements.age14,
          ageTextVersion: ACK_TEXT_VERSIONS.age14,
          termsAgreed: input.agreements.terms,
          termsTextVersion: ACK_TEXT_VERSIONS.terms,
          privacyNoticeAcknowledged: input.agreements.privacyNotice,
          privacyNoticeTextVersion: ACK_TEXT_VERSIONS.privacyNotice,
        },
        idempotent: false,
      })
      try {
        return await this.login(email, input.password)
      } catch (e) {
        throw new SignedUpLoginError(email, { cause: e })
      }
    },
    async login(email, password) {
      const r = await request<{ accessToken: string }>(
        "POST",
        endpoints.login,
        { body: { email, password }, idempotent: false },
      )
      token.set(r.accessToken)
      try {
        return await me()
      } catch (e) {
        // 내 정보를 못 받으면 로그인하지 않은 상태로 되돌려요(토큰만 남아 반쯤 로그인된 상태를 막아요).
        // 재발급해도 LOGIN_REQUIRED라 세션이 이미 끝났으면(토큰 없음) 서버도 받지 않으니 로그아웃을 보내지 않아요
        if (token.get()) await revoke().catch(() => undefined)
        token.set(undefined)
        throw e
      }
    },
    restore() {
      restoring ??= (async () => {
        try {
          // 리프레시 쿠키(HttpOnly, Path=/api/auth/refresh)는 브라우저가 붙여요
          await refresh()
          return await me()
        } catch (e) {
          // 쿠키가 없거나 폐기됐으면(재발급 401), 또는 탈퇴한 회원의 토큰이면(내 정보 401) 로그인 전이에요.
          // 연결 오류·서버 오류(429·5xx)는 로그아웃하지 않고 그대로 알려요(#191)
          if (!isUnauthorized(e)) throw e
          token.set(undefined)
          return null
        } finally {
          restoring = undefined
        }
      })()
      return restoring
    },
    // 로그아웃이 서버에서 끝났을 때만 토큰을 지워요. 연결 오류·서버 오류로 실패하면 토큰을 남기고 오류를 그대로 알려,
    // 화면이 로그인 상태를 지키고 다시 누를 수 있게 해요(실패를 삼키면 리프레시 쿠키가 남아 새로고침할 때 다시 로그인돼요).
    // 액세스 토큰이 만료(auth.access.ttl 15분)됐으면 요청 함수가 재발급한 뒤 한 번 더 보내요(06 4-1 logout).
    async logout() {
      try {
        await revoke()
      } catch (e) {
        // 재발급도 401(LOGIN_REQUIRED·REFRESH_REUSED)이면 쿠키가 없거나 폐기된 것이라 이미 끝난 세션이에요
        if (!isUnauthorized(e)) throw e
      }
      token.set(undefined)
    },
  }
}
