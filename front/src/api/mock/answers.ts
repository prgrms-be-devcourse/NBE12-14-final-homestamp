import { sendAnswers, type AnswerCard, type AnswersApi } from "@/api/answers"
import { ApiError } from "@/api/errors"
import type { RepairCasesApi } from "@/api/repair-cases"
import type { Session } from "@/api/types"
import { canAccessRoom, sideOf } from "@/lib/workflows"
import { versionOf } from "@/lib/versions"
import type { MockStore } from "./store"

// 목업 확인 카드 API: 서버 대신 저장소의 수리 건에서 내가 답할 것을 만들고, 고른 답은 목업 수리 건 API로 보내요.
// 목업은 수리 건의 하자 확인·종료 확인만 카드로 만들어요(다른 기록의 답은 그 화면에서). 서버는 모든 응답 요청을 줘요.

// 하자 확인은 기한을 넘기면 상대가 혼자 수리를 진행할 수 있어 "먼저" 칸이에요(03 1-4 "72시간 뒤")
export function mockCards(store: MockStore, s: Session): AnswerCard[] {
  const d = store.getState()
  const cards: AnswerCard[] = []
  for (const room of d.rooms) {
    const side = sideOf(room, s.accountId)
    if (!side || !canAccessRoom(room, side)) continue
    for (const r of d.repairs) {
      if (r.roomId !== room.id || r.hidden) continue
      const open = r.status !== "처리 완료" || Boolean(r.soloClosed)
      const base = {
        targetId: r.id,
        roomId: room.id,
        roomName: room.name,
        title: `${r.title} · ${r.zone}`,
        openedAt: r.createdAt ?? r.date,
      }
      if (
        r.author !== side &&
        open &&
        (r.ack === "확인 대기" || r.ack === "상대 미확인")
      )
        cards.push({
          ...base,
          requestId: `defect:${r.id}`,
          kind: "DEFECT_CONFIRM",
          detail: r.description,
          seenVersionNo: versionOf(r),
          first: r.ack === "확인 대기",
          soloBy: r.author,
          effect: "확인해야 하자로 인정돼요",
          answers: ["ACK", "NEED_MORE", "DISPUTE"],
        })
      if (r.closeBy && r.closeBy !== side && r.status !== "처리 완료")
        cards.push({
          ...base,
          requestId: `close:${r.id}`,
          kind: "CLOSE_CONFIRM",
          detail: "수리가 끝났다고 확인을 요청했어요",
          first: false,
          effect: "확인해야 수리가 둘 다 끝난 것으로 남아요",
          answers: ["ACK", "NEED_MORE"],
        })
    }
  }
  return cards
}

const notInMock = () =>
  new ApiError({
    status: 0,
    code: "NOT_IN_MOCK",
    detail: "목업에서는 이 기록 화면에서 답해 주세요.",
  })

export function createMockAnswers(
  store: MockStore,
  repairCases: RepairCasesApi,
): AnswersApi {
  return {
    list: async (s) => ({ cards: mockCards(store, s), connected: true }),
    send: (s, cards, choices) =>
      sendAnswers(cards, choices, async (req) => {
        const m = req.path.match(
          /^\/api\/repair-cases\/([^/]+)\/(respond|confirm-close|not-yet)$/,
        )
        if (!m) throw notInMock()
        const id = decodeURIComponent(m[1])
        const body = (req.body ?? {}) as {
          answer?: "ACK" | "NEED_MORE" | "DISPUTE"
          reason?: string
          seenVersionNo?: number
        }
        if (m[2] === "respond")
          return repairCases.respond(s, id, {
            answer: body.answer!,
            reason: body.reason,
            seenVersionNo: body.seenVersionNo ?? 1,
          })
        if (m[2] === "confirm-close") return repairCases.confirmClose(s, id)
        return repairCases.notYet(s, id, { reason: body.reason ?? "" })
      }),
  }
}
