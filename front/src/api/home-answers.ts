import { useEffect, useState } from "react"
import type { AnswerCard } from "./answers"
import { cardOrder } from "@/lib/answer-cards"
import { useApi } from "./hooks"

// 호실마다 내가 답할 요청(GET /api/me/home toAnswer, 06 4-2). toAnswer는 상한 없는 전체 목록이라 호실별로 세도 일부만 센 수가 아니에요.
// 읽는 중·읽기 실패는 0건과 다르게 둬요. 0건으로 보면 답할 요청이 있는데 "새로 답할 일이 없어요"가 보여요(#800)
export type HomeAnswers =
  | { status: "loading" }
  | { status: "failed" }
  // 홈 API가 이 앱에 아직 연결되지 않음(NOT_CONNECTED, 목업 전용 판). 셀 수 없으니 예전 문구를 그대로 둬요
  | { status: "unavailable" }
  | { status: "ready"; byRoom: ReadonlyMap<string, readonly AnswerCard[]> }

// 그 호실 요청을 홈 확인 카드가 넘기는 순서("먼저" 칸부터, 칸 안은 열린 순서, lib/answer-cards cardOrder)로 묶어요.
// 그래서 호실 카드의 [확인하기]가 확인 카드의 그 호실 첫 장과 같은 요청을 열어요
export function answersByRoom(
  cards: readonly AnswerCard[],
): ReadonlyMap<string, readonly AnswerCard[]> {
  const byRoom = new Map<string, AnswerCard[]>()
  for (const c of cardOrder(cards)) {
    const list = byRoom.get(c.roomId)
    if (list) list.push(c)
    else byRoom.set(c.roomId, [c])
  }
  return byRoom
}

// 계정이 바뀌거나 refresh가 바뀌면 다시 읽어요. 기록을 다시 받을 때(응답 뒤 등)도 다시 읽어요(확인 카드와 같음).
// 다시 읽는 동안은 같은 계정의 앞 결과를 그대로 둬요(문구가 깜빡이지 않게). 다시 읽다 실패하면 앞 결과를 버려요(답한 뒤의 옛 수를 보이지 않게)
export function useHomeAnswers(
  accountId: string | undefined,
  refresh: string,
): HomeAnswers {
  const api = useApi()
  const [tick, setTick] = useState(0)
  const [loaded, setLoaded] = useState<{
    accountId: string
    value: HomeAnswers
  }>()
  useEffect(() => api.records.subscribe(() => setTick((t) => t + 1)), [api])
  useEffect(() => {
    if (!accountId) return
    let alive = true
    api.answers.list({ accountId }).then(
      ({ cards, connected }) => {
        if (!alive) return
        setLoaded({
          accountId,
          value: connected
            ? { status: "ready", byRoom: answersByRoom(cards) }
            : { status: "unavailable" },
        })
      },
      () => {
        if (alive) setLoaded({ accountId, value: { status: "failed" } })
      },
    )
    return () => {
      alive = false
    }
  }, [api, accountId, refresh, tick])
  // 계정이 없으면(로그인 전) 읽지 않으니 셀 수 없어요. 예전 문구를 그대로 둬요
  if (!accountId) return { status: "unavailable" }
  if (loaded?.accountId !== accountId) return { status: "loading" }
  return loaded.value
}

// 서버 nextStep이 NONE(또는 목업에서 할 일이 없을 때)일 때 보일 문구. 답할 요청이 없다고 확인했을 때만 undefined를 돌려줘
// 기존 "새로 답할 일이 없어요"를 쓰게 해요
export function answerStepText(
  answers: HomeAnswers,
  roomId: string,
): string | undefined {
  if (answers.status === "loading") return "답할 일을 불러오는 중이에요"
  if (answers.status === "failed") return "답할 일을 불러오지 못했어요"
  if (answers.status === "unavailable") return undefined
  const n = answers.byRoom.get(roomId)?.length ?? 0
  return n ? `확인할 일 ${n}건이 있어요` : undefined
}

// 그 호실에서 확인 카드가 가장 먼저 넘기는 요청. 호실 카드 버튼이 이 요청을 답하는 화면으로 가요
export function firstAnswerOf(
  answers: HomeAnswers,
  roomId: string,
): AnswerCard | undefined {
  return answers.status === "ready"
    ? answers.byRoom.get(roomId)?.[0]
    : undefined
}
