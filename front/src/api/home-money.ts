import { useEffect, useState } from "react"
import type { HomeMoneyLine } from "./answers"
import { useApi } from "./hooks"

// 그 호실의 "수리비 정리가 남은 수리 건"(GET /api/me/home moneyLeft, 06 4-2·MONEY-5, #369). 판단은 서버가 하고 화면은 다시 계산하지 않아요.
// 읽는 중·처음 읽기 실패는 "남은 건이 없다"(빈 목록)와 다르게 둬요. 수리 목록 카드가 빈 목록일 때만 처리 완료 건을 "끝남"으로 보여요(#778 C 답)
export type RoomMoneyLeft =
  | { status: "loading" }
  | { status: "failed" }
  // 서버에 아직 없는 판(NOT_CONNECTED)이거나 moneyLeft를 주지 않는 구현(목업). 화면 계산을 그대로 써요
  | { status: "unavailable" }
  | { status: "ready"; lines: HomeMoneyLine[] }

// refresh가 바뀌면 다시 읽고, 그동안은 같은 호실의 앞 결과를 그대로 둬요(카드가 깜빡이지 않게).
// 다시 읽다 실패해도 같은 호실의 앞 결과를 둬요(A 리뷰). 처음 읽기가 실패하면 failed예요. roomId가 없으면 읽지 않아요(빈 목록)
export function useRoomMoneyLeft(
  accountId: string | undefined,
  roomId: string | undefined,
  refresh: string,
): RoomMoneyLeft {
  const api = useApi()
  const [loaded, setLoaded] = useState<{
    key: string
    scope: string
    value: RoomMoneyLeft
  }>()
  const scope = `${accountId ?? ""}:${roomId ?? ""}`
  const key = `${scope}:${refresh}`
  useEffect(() => {
    if (!accountId || !roomId) return
    let alive = true
    api.answers.list({ accountId }).then(
      ({ moneyLeft, connected }) => {
        if (alive)
          setLoaded({
            key,
            scope,
            value:
              connected && moneyLeft
                ? {
                    status: "ready",
                    lines: moneyLeft.filter((m) => m.roomId === roomId),
                  }
                : { status: "unavailable" },
          })
      },
      () => {
        if (alive)
          setLoaded((prev) => ({
            key,
            scope,
            value:
              prev?.scope === scope && prev.value.status === "ready"
                ? prev.value
                : { status: "failed" },
          }))
      },
    )
    return () => {
      alive = false
    }
  }, [api, accountId, roomId, key, scope])
  if (!accountId || !roomId) return { status: "ready", lines: [] }
  return loaded?.scope === scope ? loaded.value : { status: "loading" }
}

// 홈 돈 카드·돈 탭이 쓰는 줄. 받은 때만 그리고, 읽는 중·실패·없는 판이면 카드를 띄우지 않아요(내가 답할 것과 같음)
export function moneyLinesOf(state: RoomMoneyLeft): HomeMoneyLine[] {
  return state.status === "ready" ? state.lines : []
}
