import { useEffect } from "react"
import { useApi } from "@/api/hooks"
import type { HomeStampApi } from "@/api/types"
import { dropShown, takeShown, type ShownScreen } from "@/api/member-sms-link"

// 그 요청을 그리는 화면이 자기 데이터를 받아 그린 뒤 맡겨 둔 한 건짜리 묶음 shown을 한 번 불러요(#678).
// displayed: 이 화면이 그 대상을 실제로 그렸음. failed: 그 데이터를 받지 못함(404·권한·연결 오류) → 버려요.
// 꺼내는 것은 한 번뿐이라 다시 그려지거나 연타해도 한 번이에요. shown 실패는 조용히 둬요(다음 목록·열기에서 다시 적힘)
export function useShownOnDisplay({
  accountId,
  roomId,
  screen,
  subjectId,
  displayed,
  failed,
}: {
  accountId: string
  roomId: string
  screen: ShownScreen
  subjectId?: string
  displayed: boolean
  failed: boolean
}) {
  const api = useApi()
  useEffect(() => {
    if (!accountId || !roomId) return
    if (failed) {
      dropShown(roomId, screen)
      return
    }
    if (!displayed) return
    markHeldShown(api, accountId, roomId, screen, subjectId)
  }, [api, accountId, roomId, screen, subjectId, displayed, failed])
}

// 맡긴 것이 이 화면 것이면 꺼내 shown을 불러요(한 번). 화면 효과가 아닌 곳(App의 호실·정산 받기)도 이것을 불러요
export function markHeldShown(
  api: HomeStampApi,
  accountId: string,
  roomId: string,
  screen: ShownScreen,
  subjectId?: string,
) {
  const shown = takeShown(accountId, roomId, screen, subjectId)
  if (!shown) return
  api
    .markRequestsShown(
      { accountId },
      roomId,
      shown.requestIds,
      shown.openedNoticeId,
    )
    .catch(() => undefined)
}
