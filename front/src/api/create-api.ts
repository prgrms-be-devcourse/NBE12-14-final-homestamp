import type { HomeStampApi } from "./types"
import { createHttpApi } from "./http-api"
import { session } from "./auth"

// 화면이 쓸 API를 만드는 곳. 계정 요청과 같은 세션(api/auth의 session)을 써서,
// 토큰이 만료되면 함께 재발급을 기다려요(#191).
export function createApi(): HomeStampApi {
  return createHttpApi(session.request)
}
