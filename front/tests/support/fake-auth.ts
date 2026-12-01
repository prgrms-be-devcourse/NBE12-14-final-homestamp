import {
  CODE_REPLACED_MESSAGE,
  DAILY_LIMIT_MESSAGE,
  NAME_MAX,
  NAME_RULE,
  PASSWORD_CHECK_DAILY_MEMBER,
  PASSWORD_RULE,
  VERIFY_ATTEMPTS_MAX,
  VERIFY_CODE_TTL_MS,
  VERIFY_DAILY_PER_PHONE,
  VERIFY_RESEND_INTERVAL_S,
  validPassword,
  type Account,
  type AuthApi,
  type VerificationPurpose,
  type WithdrawPreview,
} from "../../src/api/auth"
import { ApiError } from "../../src/api/errors"
import {
  isMobilePhone,
  MOBILE_PHONE_MESSAGE,
  normalizePhone,
} from "../../src/lib/phone"

// 테스트용 고정 인증번호
export const DEV_FIXED_CODE = "123456"
// 테스트용 확인 계정(임차인·임대인)
export const DEV_ACCOUNTS = [
  {
    id: "dev-tenant",
    email: "test@gmail.com",
    password: "aaaa1111",
    name: "김냥냥",
    phone: "01011112222",
  },
  {
    id: "dev-landlord",
    email: "test1@gmail.com",
    password: "aaaa1111",
    name: "박주인",
    phone: "01012341234",
  },
] as const
/* ── 테스트용 계정 대역: 메모리 계정 저장소 ──
   화면 코드는 늘 서버(createHttpAuth)를 써요(#711). 화면 테스트가 App의 createAuth 자리에 이 대역을 넣어요.
   문자를 실제로 보내지 않으므로 delivered=false를 돌려주고, 화면은 '문자를 보내지 않았어요'를 그대로 알립니다.
   인증번호는 개발자 콘솔에만 남깁니다. 규칙(5분·5회, 이메일·번호 중복, 비밀번호)은 명세와 같게 검사해요. */
interface LocalAccount extends Omit<
  Account,
  "pendingAcknowledgements" | "smsEnabled"
> {
  password: string
  smsEnabled?: boolean
}
export function createLocalAuth(): AuthApi {
  const accounts: LocalAccount[] = DEV_ACCOUNTS.map((a) => ({ ...a }))
  const codes = new Map<
    string,
    {
      phone: string
      purpose: VerificationPurpose
      code: string
      expires: number
      tries: number
      replaced?: boolean
    }
  >()
  // 같은 번호의 인증 진행(ACC-1g): 마지막 보낸 시각, 오늘 보낸 횟수, 지금 쓸 수 있는 인증
  // 같은 인증 진행은 (번호, 목적)이에요(05 phone_verification)
  const sends = new Map<
    string,
    { lastAt: number; day: string; count: number; current?: string }
  >()
  const tokens = new Map<
    string,
    { phone: string; purpose: VerificationPurpose }
  >()
  // 인증 표는 목적이 같은 API에만 써요(06 4-1 verify)
  const ticketPhone = (t: string, purpose: VerificationPurpose) => {
    const v = tokens.get(t)
    return v?.purpose === purpose ? v.phone : undefined
  }
  let current: Account | null = null
  const fail = (code: string, detail: string, status = 400): never => {
    throw new ApiError({ status, code, detail })
  }
  // 서버 없이 개발할 때는 문구 판이 바뀌지 않아 다시 확인할 문구가 없어요(가입 판 = 지금 판, ACK_TEXT_VERSIONS)
  const strip = (a: LocalAccount): Account => ({
    id: a.id,
    email: a.email,
    name: a.name,
    phone: a.phone,
    smsEnabled: a.smsEnabled ?? true,
    pendingAcknowledgements: [],
  })
  const signedIn = () =>
    current ??
    fail("LOGIN_REQUIRED", "로그인이 필요해요. 다시 로그인해 주세요.", 401)
  const signedInAccount = () => {
    const id = signedIn().id
    return accounts.find((a) => a.id === id)!
  }
  // 서버처럼 비밀번호를 보기 전에 세고, 넘으면 다음 날 0시까지 RATE_LIMITED(#269)
  const passwordChecks = new Map<string, { day: string; count: number }>()
  const countPasswordCheck = (a: LocalAccount) => {
    const now = new Date()
    const day = now.toDateString()
    const c = passwordChecks.get(a.id)
    const count = c && c.day === day ? c.count : 0
    if (count >= PASSWORD_CHECK_DAILY_MEMBER) {
      const nextDay = new Date(now)
      nextDay.setHours(24, 0, 0, 0)
      throw new ApiError({
        status: 429,
        code: "RATE_LIMITED",
        detail: "잠시 뒤에 다시 해 주세요",
        retryAfter: Math.ceil((nextDay.getTime() - now.getTime()) / 1000),
      })
    }
    passwordChecks.set(a.id, { day, count: count + 1 })
  }
  return {
    getToken: () => current?.id,
    // 서버 없이 개발할 때는 토큰이 만료되지 않아요
    onSessionEnd: () => () => undefined,
    // 서버 없이 개발할 때는 약관 확인 전 막기가 없어요
    onTermsRequired: () => () => undefined,
    async reload() {
      return signedIn()
    },
    async acknowledge() {
      return signedIn()
    },
    async requestPhoneCode(phone, purpose = "SIGNUP") {
      const n = normalizePhone(phone)
      if (!isMobilePhone(n)) fail("VALIDATION_FAILED", MOBILE_PHONE_MESSAGE)
      // 이미 가입에 쓰인 번호도 막지 않아요. 새 계정이 인증하면 이전 계정의 번호 인증이 풀려요(ACC-3a)
      const now = Date.now()
      const day = new Date(now).toDateString()
      const key = `${purpose}:${n}`
      const s = sends.get(key)
      const count = s && s.day === day ? s.count : 0
      if (count >= VERIFY_DAILY_PER_PHONE)
        fail("DAILY_LIMIT", DAILY_LIMIT_MESSAGE, 429)
      const wait = s
        ? Math.ceil((s.lastAt + VERIFY_RESEND_INTERVAL_S * 1000 - now) / 1000)
        : 0
      if (wait > 0)
        throw new ApiError({
          status: 429,
          code: "RATE_LIMITED",
          detail: `${wait}초 뒤 다시 받을 수 있어요.`,
          retryAfter: wait,
        })
      // 다시 받으면 이전 번호는 쓸 수 없어요(ACC-1g)
      const prev = s?.current ? codes.get(s.current) : undefined
      if (prev) prev.replaced = true
      const verificationId = crypto.randomUUID()
      sends.set(key, {
        lastAt: now,
        day,
        count: count + 1,
        current: verificationId,
      })
      // 임시(개발용): 확인을 쉽게 하려고 인증번호를 123456으로 고정해요. 서버 연결 전에 아래 무작위 코드로 되돌려 주세요.
      // const code = String(Math.floor(100000 + Math.random() * 900000))
      const code = DEV_FIXED_CODE
      codes.set(verificationId, {
        phone: n,
        purpose,
        code,
        expires: now + VERIFY_CODE_TTL_MS,
        tries: 0,
      })
      console.info(`[HomeStamp 개발 서버] ${n} 인증번호: ${code}`)
      return {
        verificationId,
        expiresAt: new Date(now + VERIFY_CODE_TTL_MS).toISOString(),
        delivered: false,
      }
    },
    async verifyPhoneCode(vid, code) {
      const v = codes.get(vid)
      // 다시 받은 뒤 이전 번호로 넣으면 틀린 횟수는 그대로 두고 알려요(ACC-1g)
      if (v?.replaced) fail("CODE_REPLACED", CODE_REPLACED_MESSAGE)
      if (!v || v.expires < Date.now())
        fail(
          "CODE_EXPIRED",
          "인증번호 유효 시간(5분)이 지났어요. 다시 받아 주세요.",
        )
      if (v!.tries >= VERIFY_ATTEMPTS_MAX)
        fail(
          "CODE_EXPIRED",
          `${VERIFY_ATTEMPTS_MAX}번 틀려서 이 인증번호는 쓸 수 없어요. 다시 받아 주세요.`,
        )
      if (v!.code !== code.trim()) {
        v!.tries++
        fail(
          "CODE_INVALID",
          `인증번호가 맞지 않아요. (${v!.tries}/${VERIFY_ATTEMPTS_MAX})`,
        )
      }
      codes.delete(vid)
      const phoneToken = crypto.randomUUID()
      tokens.set(phoneToken, { phone: v!.phone, purpose: v!.purpose })
      return { phoneToken }
    },
    async signup(input) {
      const phone = ticketPhone(input.phoneToken, "SIGNUP")
      if (!phone) fail("CODE_EXPIRED", "휴대폰 인증을 다시 해 주세요.")
      if (!input.agreements.age14)
        fail("AGE_CONFIRM_REQUIRED", "만 14세 이상만 가입할 수 있어요.")
      if (!input.agreements.terms || !input.agreements.privacyNotice)
        fail(
          "TERMS_REQUIRED",
          "이용약관 동의와 개인정보 처리 안내 확인이 필요해요.",
        )
      const email = input.email.trim().toLowerCase()
      if (accounts.some((a) => a.email === email))
        fail("EMAIL_TAKEN", "이미 가입한 이메일이에요.", 409)
      if (!validPassword(input.password))
        fail("VALIDATION_FAILED", `비밀번호는 ${PASSWORD_RULE}`)
      const account: LocalAccount = {
        id: crypto.randomUUID(),
        email,
        name: input.name.trim(),
        phone: phone!,
        password: input.password,
      }
      // 같은 번호로 인증한 다른 계정은 번호 인증이 풀려요(ACC-3a)
      accounts.forEach((a) => {
        if (a.phone === account.phone) a.phone = ""
      })
      accounts.push(account)
      tokens.delete(input.phoneToken)
      current = strip(account)
      return current
    },
    async login(email, password) {
      const a = accounts.find(
        (x) =>
          x.email === email.trim().toLowerCase() && x.password === password,
      )
      if (!a) fail("LOGIN_FAILED", "이메일이나 비밀번호가 맞지 않아요.", 401)
      current = strip(a!)
      return current
    },
    async restore() {
      return current
    },
    async updateAccount(patch) {
      const a = signedInAccount()
      if (patch.name !== undefined) {
        const name = patch.name.trim()
        if (!name || name.length > NAME_MAX)
          fail("VALIDATION_FAILED", NAME_RULE)
        a.name = name
      }
      if (patch.smsEnabled !== undefined) a.smsEnabled = patch.smsEnabled
      current = strip(a)
      return current
    },
    async changePassword(currentPassword, newPassword) {
      const a = signedInAccount()
      countPasswordCheck(a)
      if (a.password !== currentPassword)
        fail("PASSWORD_MISMATCH", "지금 비밀번호가 맞지 않아요")
      if (!validPassword(newPassword))
        fail("VALIDATION_FAILED", `비밀번호는 ${PASSWORD_RULE}`)
      a.password = newPassword
    },
    async resetPassword(phoneToken, newPassword) {
      if (!validPassword(newPassword))
        fail("VALIDATION_FAILED", `비밀번호는 ${PASSWORD_RULE}`)
      const phone = ticketPhone(phoneToken, "RESET")
      const a = phone ? accounts.find((x) => x.phone === phone) : undefined
      // 회원이 없는 번호도 가입 여부를 따로 알리지 않고 CODE_EXPIRED, 표는 쓰지 않아요(ACC-5c)
      if (!a) fail("CODE_EXPIRED", "휴대폰 인증을 다시 해 주세요.")
      a!.password = newPassword
      tokens.delete(phoneToken)
      // 모든 기기가 로그아웃돼요
      if (current?.id === a!.id) current = null
    },
    async logout() {
      current = null
    },
    // 탈퇴: 서버처럼 비밀번호가 비었거나 틀리면 PASSWORD_MISMATCH, 성공하면 계정을 지우고 로그인 전으로 돌아가요
    async withdraw(password) {
      const a = signedInAccount()
      countPasswordCheck(a)
      if (!password || a.password !== password)
        fail("PASSWORD_MISMATCH", "비밀번호가 맞지 않아요")
      accounts.splice(accounts.indexOf(a), 1)
      current = null
    },
    // 서버 없이 개발할 때는 상대가 연결된 적 있는지·상대가 탈퇴했는지를 알 수 없어, 06 KEEP-4e 예시와 같은 고정 값을 줘요
    async withdrawPreview() {
      signedIn()
      return { ...DEV_WITHDRAW_PREVIEW }
    },
    // 서버 없이는 동의 기록이 없어 빈 공유 내역을 줘요(06 4-2, #747)
    async sharingHistory() {
      signedIn()
      return []
    },
  }
}
// 임시(개발용) 탈퇴 전 안내 값(06 KEEP-4e: 3호실 중 2호실에 세입자 연결)
export const DEV_WITHDRAW_PREVIEW: WithdrawPreview = {
  sharedRooms: 2,
  counterparts: 2,
  soloRooms: 1,
  deletedOnBothWithdrawn: 0,
  openRepairs: 1,
}
