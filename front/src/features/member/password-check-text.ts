import { ApiError } from "@/api/errors"

// 비밀번호 바꾸기·탈퇴는 지금 비밀번호 확인을 합쳐 하루 10번까지만 해요(06 0-1 password.check.daily.member, #269)
export const PASSWORD_CHECK_LIMITED =
  "오늘은 비밀번호를 더 확인할 수 없어요. 내일 다시 해 주세요."
// 하루 한도는 다음 날 0시까지 기다려요. 한 시간보다 짧으면(자정 직전이거나 nginx의 짧은 제한) 서버 문구("잠시 뒤에")가 맞아요
const DAILY_WAIT_S = 60 * 60

// 지금 비밀번호 확인이 막혔을 때 보여 줄 문구. 다른 오류면 undefined
export function passwordCheckLimitedMessage(e: unknown): string | undefined {
  if (!(e instanceof ApiError) || e.code !== "RATE_LIMITED") return undefined
  return e.retryAfter !== undefined && e.retryAfter >= DAILY_WAIT_S
    ? PASSWORD_CHECK_LIMITED
    : e.message
}
