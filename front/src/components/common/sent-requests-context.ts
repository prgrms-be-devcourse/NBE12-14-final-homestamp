import { createContext } from "react"
import type { SentRequestBody, SentRequestsApi } from "@/api/sent-requests"

// 한 화면(수리 건 상세)에서 내가 보낸 요청 목록을 한 번 읽어 여러 줄이 나눠 써요(06 4-9, #536).
// 값이 없으면(링크로 보는 사람·목업) 줄을 그리지 않아요
export interface SentRequestsState {
  list: readonly SentRequestBody[]
  api: SentRequestsApi
  reload: () => void
}
export const SentRequestsContext = createContext<SentRequestsState | null>(null)
