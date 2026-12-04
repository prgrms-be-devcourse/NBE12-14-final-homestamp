import { describe, expect, test } from "vitest"
import type { Event } from "../src/data/demo"
import { currentReasons } from "../src/lib/current-reasons"

// 지금 걸린 상대의 사유는 서버 경과의 행동 순서로만 찾아요(시각 비교 없음).
// 흐름: 보충 요청 → 보충하고 다시 요청 → 맞아요 → 수리 → 종료 요청 → 아직 안 됐어요 → 다시 종료 요청 → 종료 확인
let n = 0
const ev = (
  type: string,
  by: "임차인" | "임대인",
  extra: { answer?: string; reason?: string; id?: string } = {},
): Event => ({
  id: `e${++n}`,
  roomId: "r1",
  text: type,
  by,
  at: `2026-12-03T0${n % 10}:00:00Z`,
  target: { kind: "repair", id: extra.id ?? "c1" },
  ref: { kind: "REPAIR_CASE", id: extra.id ?? "c1" },
  action: {
    type,
    ...(extra.answer ? { answer: extra.answer } : {}),
    ...(extra.reason ? { reason: extra.reason } : {}),
  },
})
const base = { id: "c1", closeBy: undefined } as const

describe("지금 걸린 상대의 사유", () => {
  const register = ev("REGISTER", "임차인")
  const needMore = ev("RESPOND_DEFECT", "임대인", {
    answer: "NEED_MORE",
    reason: "아래쪽도 찍어 주세요",
  })
  const supplement = ev("SUPPLEMENT", "임차인", { reason: "더 찍었어요" })
  const ack = ev("RESPOND_DEFECT", "임대인", { answer: "ACK" })
  const start = ev("START_REPAIR", "임대인")
  const requestClose = ev("REQUEST_CLOSE", "임대인")
  const notYet = ev("NOT_YET", "임차인", { reason: "아직 물이 새요" })
  const requestAgain = ev("REQUEST_CLOSE", "임대인")

  test("보충 요청을 받으면 그 사유가 보인다", () => {
    expect(
      currentReasons({ ...base, ack: "보충 요청", status: "확인 전" }, [
        register,
        needMore,
      ]).defect,
    ).toMatchObject({ by: "임대인", reason: "아래쪽도 찍어 주세요" })
  })

  test("보충하고 다시 요청한 뒤에는 지난 사유를 보이지 않는다", () => {
    // 서버 하자 인정은 다시 확인 대기지만, 같은 보충 요청 상태가 남아 있어도 마지막이 보충이면 보이지 않아요
    expect(
      currentReasons({ ...base, ack: "보충 요청", status: "확인 전" }, [
        register,
        needMore,
        supplement,
      ]),
    ).toEqual({})
  })

  test("이견은 이견 답의 사유만 보이고 보충 요청 사유와 섞이지 않는다", () => {
    const dispute = ev("RESPOND_DEFECT", "임대인", {
      answer: "DISPUTE",
      reason: "원래 있던 얼룩이에요",
    })
    expect(
      currentReasons({ ...base, ack: "이견", status: "확인 전" }, [
        register,
        needMore,
        supplement,
        dispute,
      ]).defect?.reason,
    ).toBe("원래 있던 얼룩이에요")
    // 답이 지금 하자 인정과 다르면(보충 요청인데 마지막이 이견) 보이지 않아요
    expect(
      currentReasons({ ...base, ack: "보충 요청", status: "확인 전" }, [
        dispute,
      ]),
    ).toEqual({})
  })

  test("종료 요청에 아직 안 됐어요로 답하면 처리 중으로 돌아가 그 사유가 보인다", () => {
    expect(
      currentReasons({ ...base, ack: "확인됨", status: "처리 중" }, [
        register,
        ack,
        start,
        requestClose,
        notYet,
      ]).notYet,
    ).toMatchObject({ by: "임차인", reason: "아직 물이 새요" })
  })

  test("다시 종료를 요청했거나 끝났으면 지난 거절 사유는 보이지 않는다", () => {
    const flow = [register, ack, start, requestClose, notYet, requestAgain]
    expect(
      currentReasons(
        { ...base, ack: "확인됨", status: "처리 중", closeBy: "임대인" },
        flow,
      ),
    ).toEqual({})
    const confirm = ev("CONFIRM_CLOSE", "임차인")
    expect(
      currentReasons({ ...base, ack: "확인됨", status: "처리 완료" }, [
        ...flow,
        confirm,
      ]),
    ).toEqual({})
  })

  test("다른 수리 건의 행동이나 목업 경과(action 없음)는 보지 않는다", () => {
    const other = ev("NOT_YET", "임차인", { reason: "남의 건", id: "c2" })
    const mock: Event = {
      id: "m1",
      roomId: "r1",
      text: "x",
      by: "임대인",
      at: "",
      target: { kind: "repair", id: "c1" },
    }
    expect(
      currentReasons({ ...base, ack: "확인됨", status: "처리 중" }, [
        start,
        other,
        mock,
      ]),
    ).toEqual({})
  })
})
