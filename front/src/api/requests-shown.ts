import { useEffect, useState } from "react"
import type { AnswerCard } from "./answers"
import { useApi } from "./hooks"
import type { HomeStampApi } from "./types"

// 연결·다시 공유를 마친 화면의 "확인할 것 N건"이 쓰는 읽기와 열람 적기(06 LINK-1e·CONS-3k·4-1, #471·#751).
// 모은 문자 링크의 묶음 목록(BatchList)은 openedNoticeId를 함께 보내는 다른 길이라 여기를 쓰지 않아요.

// 06 4-1 requests/shown 한 번에 보낼 수 있는 요청 수(넘으면 VALIDATION_FAILED)
export const SHOWN_LIMIT = 100

// 화면에 그린 카드 가운데 서버 응답 요청 ID가 있는 것만, 겹치지 않게(화면이 만든 임시 카드 키는 보내지 않음)
export function shownRequestIds(cards: readonly AnswerCard[]): string[] {
  return [
    ...new Set(
      cards.flatMap((c) => (c.serverRequestId ? [c.serverRequestId] : [])),
    ),
  ]
}

// 100개씩 나눠 차례로 보내요. 실패는 화면에 알리지 않아요: 열람이 적히지 않으면 평소처럼 모으기 뒤 문자가 가요(#716)
export async function markShownInChunks(
  api: HomeStampApi,
  accountId: string,
  roomId: string,
  requestIds: readonly string[],
) {
  for (let i = 0; i < requestIds.length; i += SHOWN_LIMIT) {
    await api
      .markRequestsShown(
        { accountId },
        roomId,
        requestIds.slice(i, i + SHOWN_LIMIT),
      )
      .catch(() => undefined)
  }
}

// 그 호실에서 내가 답할 것(GET /api/me/home toAnswer). 불러오는 중이면 undefined, 실패하면 빈 목록이에요.
// 실패를 빈 목록으로 두어 목록을 띄우지 않고 shown도 부르지 않아요. roomId가 없으면 읽지 않아요
export function useRoomAnswers(
  accountId: string,
  roomId: string | undefined,
): AnswerCard[] | undefined {
  const api = useApi()
  const [loaded, setLoaded] = useState<{
    key: string
    cards: AnswerCard[]
  }>()
  const key = `${accountId}:${roomId ?? ""}`
  useEffect(() => {
    if (!accountId || !roomId) return
    let alive = true
    api.answers.list({ accountId }).then(
      ({ cards }) => {
        if (alive)
          setLoaded({ key, cards: cards.filter((c) => c.roomId === roomId) })
      },
      () => {
        if (alive) setLoaded({ key, cards: [] })
      },
    )
    return () => {
      alive = false
    }
  }, [api, accountId, roomId, key])
  if (!accountId || !roomId) return []
  return loaded?.key === key ? loaded.cards : undefined
}
