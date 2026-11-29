import {
  sendAnswers,
  type AnswerCard,
  type AnswerChoice,
  type AnswersApi,
} from "@/api/answers"
import { ApiError } from "@/api/errors"
import { proposalIdOf } from "@/api/records"
import type { RepairCasesApi } from "@/api/repair-cases"
import type { Session } from "@/api/types"
import { won, type DemoState, type Repair, type Role } from "@/data/demo"
import {
  agreeProposal,
  answerCorrection,
  clearWait,
  disputeProposal,
  openPaymentDispute,
  proposalTotalMismatch,
  recheckAgreement,
  respondPayment,
} from "@/lib/repair-rules"
import { canAccessRoom, sideOf } from "@/lib/workflows"
import {
  assertSeenVersion,
  VERSION_CONFLICT_MESSAGE,
  versionOf,
} from "@/lib/versions"
import { recordAction, type MockStore } from "./store"

// 목업 확인 카드 API: 서버 대신 저장소의 수리 건에서 내가 답할 것을 만들고, 고른 답은 서버처럼 규칙을 거쳐 저장소에 남겨요.
// 목업이 카드로 만드는 것: 수리 건의 하자 확인·종료 확인·바뀐 상황, 지불 금액, 고친 내용, 부담 제안.
// 송금 확인·정산 끝내기·거주 종료는 목업에서 그 기록 화면에서 답해요. 서버는 모든 응답 요청을 줘요.

const ANSWERS_3 = ["ACK", "NEED_MORE", "DISPUTE"] as const
const shown = (v: string | number) => (typeof v === "number" ? won(v) : v)

// 하자 확인은 기한을 넘기면 상대가 혼자 수리를 진행할 수 있어 "먼저" 칸이에요(03 1-4 "72시간 뒤")
export function mockCards(store: MockStore, s: Session): AnswerCard[] {
  const d = store.getState()
  const cards: AnswerCard[] = []
  for (const room of d.rooms) {
    const side = sideOf(room, s.accountId)
    if (!side || !canAccessRoom(room, side)) continue
    if (room.status === "정산 완료" || room.preJoinOf) continue
    for (const r of d.repairs) {
      if (r.roomId !== room.id || r.hidden) continue
      const open = r.status !== "처리 완료" || Boolean(r.soloClosed)
      const base = {
        roomId: room.id,
        roomName: room.name,
        openedAt: r.createdAt ?? r.date,
        first: false,
      }
      const title = (what: string) => `${r.title} · ${what}`
      if (
        r.author !== side &&
        open &&
        (r.ack === "확인 대기" || r.ack === "상대 미확인")
      )
        cards.push({
          ...base,
          requestId: `defect:${r.id}`,
          kind: "DEFECT_CONFIRM",
          targetId: r.id,
          title: title(r.zone),
          detail: r.description,
          seenVersionNo: versionOf(r),
          first: r.ack === "확인 대기",
          soloBy: r.author,
          effect: "확인해야 하자로 인정돼요",
          answers: ANSWERS_3,
        })
      if (r.closeBy && r.closeBy !== side && r.status !== "처리 완료")
        cards.push({
          ...base,
          requestId: `close:${r.id}`,
          kind: "CLOSE_CONFIRM",
          targetId: r.id,
          title: title(r.zone),
          detail: "수리가 끝났다고 확인을 요청했어요",
          effect: "확인해야 수리가 둘 다 끝난 것으로 남아요",
          answers: ["ACK", "NEED_MORE"],
        })
      for (const n of r.progressNotes || [])
        if (n.asksCheck && n.by !== side && !n.response)
          cards.push({
            ...base,
            requestId: `situation:${n.id}`,
            kind: "SITUATION_CHECK",
            targetId: n.id,
            title: title("바뀐 상황"),
            detail: n.text,
            openedAt: n.at,
            effect: "확인하면 바뀐 상황을 둘 다 본 것으로 남아요",
            answers: ANSWERS_3,
          })
      for (const p of r.payments || []) {
        if (p.by !== side && !p.confirmed && !openPaymentDispute(p))
          cards.push({
            ...base,
            requestId: `amount:${p.id}`,
            kind: "AMOUNT_CONFIRM",
            targetId: p.id,
            title: title(`지불 ${won(p.amount)}`),
            detail: p.evidence,
            seenVersionNo: versionOf(p),
            openedAt: p.at ?? base.openedAt,
            effect: "확인해야 수리비 나누기에 들어가요",
            answers: ANSWERS_3,
          })
      }
      const corrections = [
        ...(r.corrections || []).map((c) => ({ c, version: versionOf(r) })),
        ...(r.payments || []).flatMap((p) =>
          (p.corrections || []).map((c) => ({ c, version: versionOf(p) })),
        ),
      ]
      for (const { c, version } of corrections)
        if (c.status === "확인 대기" && c.by !== side)
          cards.push({
            ...base,
            requestId: `correction:${c.id}`,
            kind: "CORRECTION_CONFIRM",
            targetId: c.id,
            title: title(`고친 내용(${c.field})`),
            detail: `${shown(c.from)} → ${shown(c.to)}`,
            seenVersionNo: version,
            openedAt: c.at,
            effect: "확인해야 고친 내용이 반영돼요",
            answers: ANSWERS_3,
          })
      const pr = r.proposal
      if (pr && pr.status === "합의 대기" && pr.by !== side)
        cards.push({
          ...base,
          requestId: `proposal:${r.id}`,
          kind: "PROPOSAL",
          targetId: proposalIdOf(r.id),
          title: title(`부담 제안 ${won(pr.amount)}`),
          detail: pr.reason,
          openedAt: pr.at ?? base.openedAt,
          effect: "동의하면 이 나누기로 합의돼요",
          answers: ["ACK", "DISPUTE"],
          // 합계가 전체 금액과 다르면 동의할 수 없어 기록 화면에서 새 안을 내요
          openInRecord: Boolean(proposalTotalMismatch(r)) || undefined,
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

// 규칙 위반(화면 규칙 함수가 던진 오류)을 서버 오류 모양으로(06 5장: 409 VERSION_CONFLICT·INVALID_STATE)
const asApiError = (e: unknown) =>
  e instanceof ApiError
    ? e
    : new ApiError({
        status: 409,
        code:
          e instanceof Error && e.message === VERSION_CONFLICT_MESSAGE
            ? "VERSION_CONFLICT"
            : "INVALID_STATE",
        detail: e instanceof Error ? e.message : undefined,
      })

const kindOf = (c: AnswerChoice) =>
  c.answer === "NEED_MORE" ? ("보류" as const) : ("이견" as const)

export function createMockAnswers(
  store: MockStore,
  repairCases: RepairCasesApi,
): AnswersApi {
  // 기록이 든 수리 건과 내 측을 찾아 규칙을 거쳐 바꿔요(서버처럼 행동 기록과 상대 알림도 남겨요)
  function act(
    s: Session,
    find: (r: Repair) => boolean,
    text: string,
    update: (r: Repair, role: Role) => void,
  ) {
    const d: DemoState = store.getState()
    const repair = d.repairs.find(find)
    const room = repair && d.rooms.find((x) => x.id === repair.roomId)
    const role = room && sideOf(room, s.accountId)
    if (!repair || !room || !role || !canAccessRoom(room, role))
      throw new ApiError({
        status: 404,
        code: "NOT_FOUND",
        detail: "찾을 수 없는 기록이에요.",
      })
    try {
      recordAction(
        store,
        role,
        text,
        (draft) =>
          update(
            draft.repairs.find((x) => x.id === repair.id)!,
            role,
          ),
        { roomId: room.id, target: { kind: "repair", id: repair.id } },
      )
    } catch (e) {
      throw asApiError(e)
    }
  }

  return {
    list: async (s) => ({ cards: mockCards(store, s), connected: true }),
    send: (s, cards, choices) =>
      sendAnswers(cards, choices, async (_req, _key, card, choice) => {
        const reason = choice.reason?.trim() ?? ""
        const ack = choice.answer === "ACK"
        switch (card.kind) {
          case "DEFECT_CONFIRM":
            return repairCases.respond(s, card.targetId, {
              answer: choice.answer,
              reason: reason || undefined,
              seenVersionNo: card.seenVersionNo ?? 1,
            })
          case "CLOSE_CONFIRM":
            return ack
              ? repairCases.confirmClose(s, card.targetId)
              : repairCases.notYet(s, card.targetId, { reason })
          case "SITUATION_CHECK": {
            const repair = store
              .getState()
              .repairs.find((r) =>
                r.progressNotes?.some((n) => n.id === card.targetId),
              )
            if (!repair) throw asApiError(new Error("찾을 수 없는 기록이에요."))
            return repairCases.respondProgressNote(
              s,
              repair.id,
              card.targetId,
              { answer: choice.answer, reason: reason || undefined },
            )
          }
          case "AMOUNT_CONFIRM":
            return act(
              s,
              (r) => Boolean(r.payments?.some((p) => p.id === card.targetId)),
              ack
                ? `지불 금액 확인 · 본 모습 ${card.seenVersionNo ?? 1}번`
                : `지불 금액 ${choice.answer === "NEED_MORE" ? "보충 요청" : "이견"} · ${reason}`,
              (r, role) => {
                const p = r.payments!.find((x) => x.id === card.targetId)!
                if (!ack) return respondPayment(p, role, kindOf(choice), reason)
                if (p.by === role)
                  throw new Error("내가 남긴 지불에는 답할 수 없어요.")
                assertSeenVersion(p, card.seenVersionNo)
                p.confirmed = true
                clearWait(r, `pay:${p.id}`)
                recheckAgreement(r)
              },
            )
          case "CORRECTION_CONFIRM":
            return act(
              s,
              (r) =>
                Boolean(
                  r.corrections?.some((c) => c.id === card.targetId) ||
                  r.payments?.some((p) =>
                    p.corrections?.some((c) => c.id === card.targetId),
                  ),
                ),
              ack
                ? `고친 내용 확인 · 본 모습 ${card.seenVersionNo ?? 1}번`
                : `고친 내용 ${choice.answer === "NEED_MORE" ? "보충 요청" : "이견"} · ${reason}`,
              (r, role) =>
                answerCorrection(
                  r,
                  role,
                  card.targetId,
                  ack,
                  reason,
                  kindOf(choice),
                ),
            )
          case "PROPOSAL":
            return act(
              s,
              (r) => proposalIdOf(r.id) === card.targetId,
              ack ? "부담 제안 동의" : `부담 제안 이견 · ${reason}`,
              (r, role) =>
                ack ? agreeProposal(r, role) : disputeProposal(r, role, reason),
            )
          default:
            throw notInMock()
        }
      }),
  }
}
