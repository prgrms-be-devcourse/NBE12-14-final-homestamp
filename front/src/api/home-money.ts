import { useEffect, useState } from "react"
import type { HomeMoneyLine } from "./answers"
import { useApi } from "./hooks"

// 그 호실의 "수리비 정리가 남은 수리 건"(GET /api/me/home moneyLeft, 06 4-2·MONEY-5, #369). 판단은 서버가 하고 화면은 다시 계산하지 않아요.
// 처음 불러오는 중이면 undefined, 처음 읽기가 실패하면 빈 목록이에요(돈 카드를 띄우지 않음, 내가 답할 것과 같음).
// refresh가 바뀌면 다시 읽고, 그동안은 같은 호실의 앞 결과를 그대로 둬요(카드가 깜빡이지 않게). roomId가 없으면 읽지 않아요
export function useRoomMoneyLeft(
  accountId: string | undefined,
  roomId: string | undefined,
  refresh: string,
): HomeMoneyLine[] | undefined {
  const api = useApi()
  const [loaded, setLoaded] = useState<{
    key: string
    scope: string
    lines: HomeMoneyLine[]
  }>()
  const scope = `${accountId ?? ""}:${roomId ?? ""}`
  const key = `${scope}:${refresh}`
  useEffect(() => {
    if (!accountId || !roomId) return
    let alive = true
    api.answers.list({ accountId }).then(
      ({ moneyLeft }) => {
        if (alive)
          setLoaded({
            key,
            scope,
            lines: (moneyLeft ?? []).filter((m) => m.roomId === roomId),
          })
      },
      () => {
        // 처음 읽기 실패면 빈 목록(카드 없음), 다시 읽다 실패하면 같은 호실의 앞 결과를 그대로 둬요(A 리뷰)
        if (alive)
          setLoaded((prev) => ({
            key,
            scope,
            lines: prev?.scope === scope ? prev.lines : [],
          }))
      },
    )
    return () => {
      alive = false
    }
  }, [api, accountId, roomId, key, scope])
  if (!accountId || !roomId) return []
  return loaded?.scope === scope ? loaded.lines : undefined
}
