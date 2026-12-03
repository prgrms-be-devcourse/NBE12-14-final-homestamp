import { useCallback } from "react"
import { useApi, useApiQuery } from "@/api/hooks"
import { errorMessage, shouldReload } from "@/api/errors"
import type { RepairCasesApi, RepairCaseView } from "@/api/repair-cases"
import type { Session } from "@/api/types"

export type RepairCommand = (
  repairs: RepairCasesApi,
  session: Session,
) => Promise<unknown>

// 수리 건 하나를 API로 읽고(availableActions 포함), 행동을 API로 보내요.
// 행동이 끝나면 다시 불러오고, VERSION_CONFLICT·INVALID_STATE·ACK_FINAL이면 다시 불러온 뒤 한 줄 안내(06 5-0).
// refreshKey: 아직 API로 옮기지 않은 다른 도메인(지불·고치기 등)이 기록을 바꾸면 다시 불러오려는 값이에요(목업 동안만).
export function useRepairCase(
  id: string,
  session: Session | null,
  refreshKey?: unknown,
  // 이 화면 밖(공용 입력 창)에서 수리 건을 바꾼 뒤 다시 불러오려고 올리는 번호
  tick = 0,
  // 행동이 끝나면 이 호실도 다시 받아요. 경과(GET /api/rooms/{id}/timeline)는 호실을 받을 때 함께 와요(#359)
  roomId?: string,
) {
  const api = useApi()
  // 응답이 어느 계정·수리 건 것인지 함께 둬요. useApiQuery는 다시 받는 동안 앞의 값을 두므로,
  // 계정이나 수리 건이 바뀐 직후 앞 건의 사진·내용이 보이지 않게 지금 것과 같을 때만 써요(#371 리뷰)
  const key = `${session?.accountId ?? ""}:${id}`
  const query = useApiQuery<{ key: string; view: RepairCaseView } | null>(
    (a) =>
      session
        ? a.repairCases.get(session, id).then((view) => ({ key, view }))
        : Promise.resolve(null),
    [id, session?.accountId, refreshKey, tick],
  )
  const { reload } = query
  const run = useCallback(
    async (call: RepairCommand): Promise<string | undefined> => {
      if (!session) return "로그인한 뒤에 할 수 있어요."
      // 수리 건과 그 호실을 함께 다시 받아요. 열린 응답 요청('내 차례')은 호실의 수리 목록에만 있어서(06 4-6)
      // 호실을 다시 받지 않으면 옛 요청이 남아요. 호실 다시 받기가 실패해도 실패로 돌려주지 않아요(다음 받기 때 다시 받아요)
      const refresh = () => {
        reload()
        if (roomId) api.records.loadRoom(session, roomId).catch(() => {})
      }
      try {
        await call(api.repairCases, session)
        refresh()
        return undefined
      } catch (e) {
        // 충돌(이미 바뀜·맞아요 뒤 이견)도 화면이 옛 상태라 성공 때와 같이 다시 받아요(F-17)
        if (shouldReload(e)) refresh()
        return errorMessage(e)
      }
    },
    [api, session, reload, roomId],
  )
  return {
    view: query.data?.key === key ? query.data.view : undefined,
    loading: query.loading,
    // 실패 원인 그대로 돌려줘요. 화면이 404(남의 건·없는 건)를 일반 오류와 가르려면 상태 코드가 있어야 해요(#270 리뷰)
    error: query.failure,
    run,
  }
}
