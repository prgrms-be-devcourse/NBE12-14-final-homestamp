import { describe, expect, test } from "vitest"
import { type Repair } from "../src/data/demo"
import { createDemo } from "./support/demo"
import { moneyLabel } from "../src/lib/activity"
import {
  nextForMe,
  repairGroup,
  repairStage,
  serverMoneyView,
} from "../src/lib/repair-stage"

// 서버 목록에서 온 것처럼 제안·정정·지불 없이 상태만 있는 수리 건(세입자가 등록)
const repair = (patch: Partial<Repair> = {}): Repair => ({
  ...structuredClone(createDemo().repairs[0]),
  id: "r-stage",
  author: "임차인",
  status: "확인 전",
  ack: "확인 대기",
  closeBy: undefined,
  soloClosed: undefined,
  proposal: undefined,
  payments: undefined,
  corrections: undefined,
  changeProposal: undefined,
  waiting: [],
  ...patch,
})

describe("수리 목록 한 단계 말", () => {
  test("수리 시작 전은 하자 이야기가 어디까지 왔는지로 나눈다", () => {
    expect(repairStage(repair()).text).toBe("확인 기다리는 중")
    expect(
      repairStage(repair({ status: "확인 완료", ack: "확인됨" })).text,
    ).toBe("수리 시작 전")
    expect(repairStage(repair({ ack: "보충 요청" })).text).toBe(
      "사진·설명이 더 필요해요",
    )
    expect(repairStage(repair({ ack: "이견" })).text).toBe("서로 기억이 달라요")
  })
  test("고치는 중 → 다 고쳤는지 확인 중 → 끝남", () => {
    expect(repairStage(repair({ status: "처리 중", ack: "확인됨" })).text).toBe(
      "고치는 중",
    )
    expect(
      repairStage(repair({ status: "처리 중", closeBy: "임대인" })).text,
    ).toBe("다 고쳤는지 확인 중")
    expect(
      repairStage(repair({ status: "처리 완료", moneyStatus: "합의됨" })),
    ).toEqual({ text: "끝남", tone: "done" })
    expect(repairStage(repair({ status: "처리 완료" })).text).toBe(
      "고침 · 수리비 정리 남음",
    )
  })
  test("합의했어도 낸 돈이 몫과 다르면 끝남이 아니다(홈 돈 카드와 같은 기준)", () => {
    const r = structuredClone(createDemo().repairs[0])
    r.status = "처리 완료"
    r.proposal!.status = "합의됨"
    r.payments = undefined
    expect(repairStage(r).text).toBe("고침 · 수리비 정리 남음")
    r.payments = [{ id: "p", by: "임대인", amount: 65000, confirmed: true }]
    expect(repairStage(r)).toEqual({ text: "끝남", tone: "done" })
  })
  test("서버가 준 수리비 상태를 제안이 없을 때 쓴다", () => {
    expect(moneyLabel(repair({ moneyStatus: "합의됨" }))).toBe("합의됨")
    expect(moneyLabel(repair())).toBe("미정")
  })
})

describe("수리 목록 묶음", () => {
  test("보충 요청을 받은 등록자는 내가 할 일, 상대는 기다리는 중", () => {
    const r = repair({ ack: "보충 요청" })
    expect(nextForMe(r, "임차인")).toBe("사진·설명 보충")
    expect(repairGroup(r, "임차인")).toBe("mine")
    expect(repairGroup(r, "임대인")).toBe("theirs")
  })
  test("이견은 누구의 차례도 아니라 진행 중", () => {
    expect(repairGroup(repair({ ack: "이견" }), "임차인")).toBe("progress")
    expect(repairGroup(repair({ ack: "이견" }), "임대인")).toBe("progress")
  })
  test("상대에게 연 응답 요청이 있으면 기다리는 중, 끝나고 수리비도 정했으면 끝난 수리", () => {
    const waiting = [{ kind: "하자 확인", by: "임대인" as const }]
    expect(repairGroup(repair({ waiting } as Partial<Repair>), "임차인")).toBe(
      "theirs",
    )
    expect(
      repairGroup(
        repair({ status: "처리 완료", moneyStatus: "합의됨" }),
        "임차인",
      ),
    ).toBe("done")
    expect(
      repairGroup(repair({ status: "처리 중", ack: "확인됨" }), "임차인"),
    ).toBe("progress")
  })
})

// 처리 완료 건의 "정리 남음"/"끝남"을 서버 moneyLeft로(#778, C 7332781665). 반례: 합의했지만 낸 돈이 몫과 다른 건
describe("서버 moneyLeft로 고르는 처리 완료 단계", () => {
  // 서버 목록 모양: 제안·지불이 없고 moneyStatus만 "합의됨"이라 화면 계산은 "끝남"이에요
  const agreedGap = repair({
    status: "처리 완료",
    ack: "확인됨",
    moneyStatus: "합의됨",
  })
  test("화면 계산만으로는 끝남으로 보이던 건(지금 동작)", () => {
    expect(repairStage(agreedGap).text).toBe("끝남")
  })
  test("서버가 남았다고 하면 정리 남음, 목록에 없으면 끝남", () => {
    expect(
      repairStage(agreedGap, false, {
        status: "ready",
        repairIds: new Set(["r-stage"]),
      }).text,
    ).toBe("고침 · 수리비 정리 남음")
    expect(
      repairStage(agreedGap, false, { status: "ready", repairIds: new Set() })
        .text,
    ).toBe("끝남")
  })
  test("읽는 중·실패면 끝남이라고 단정하지 않고 고침까지만, 끝난 수리 묶음에도 넣지 않아요", () => {
    const stage = repairStage(agreedGap, false, { status: "pending" })
    expect(stage.text).toBe("고침")
    expect(repairGroup(agreedGap, "임대인", { status: "pending" })).not.toBe(
      "done",
    )
  })
  test("정산 완료 호실은 끝남", () => {
    const undecided = repair({
      status: "처리 완료",
      ack: "확인됨",
      moneyStatus: "미정",
    })
    expect(repairStage(undecided).text).toBe("고침 · 수리비 정리 남음")
    expect(repairStage(undecided, false, { status: "settled" }).text).toBe(
      "끝남",
    )
  })
  test("처리 완료가 아니면 서버 값과 상관없이 지금과 같아요", () => {
    expect(
      repairStage(repair({ status: "처리 중", ack: "확인됨" }), false, {
        status: "pending",
      }).text,
    ).toBe("고치는 중")
  })
  test("다시 읽는 중·다시 읽다 실패(stale)면 목록에 없는 건은 고침까지만, 있는 건은 정리 남음", () => {
    const stale = {
      status: "ready" as const,
      repairIds: new Set(["other"]),
      stale: true,
    }
    expect(repairStage(agreedGap, false, stale).text).toBe("고침")
    expect(repairGroup(agreedGap, "임대인", stale)).not.toBe("done")
    expect(
      repairStage(agreedGap, false, {
        ...stale,
        repairIds: new Set(["r-stage"]),
      }).text,
    ).toBe("고침 · 수리비 정리 남음")
  })
  test("끝난 수리 묶음은 서버가 판단한 값을 따라요", () => {
    const ready = { status: "ready" as const, repairIds: new Set<string>() }
    expect(repairGroup(agreedGap, "임대인", ready)).toBe("done")
    expect(
      repairGroup(agreedGap, "임대인", {
        ...ready,
        repairIds: new Set(["r-stage"]),
      }),
    ).not.toBe("done")
    expect(repairGroup(agreedGap, "임대인", { status: "settled" })).toBe("done")
  })
})

describe("serverMoneyView: 호실 읽기 상태 → 목록 카드 값", () => {
  const room = { settled: false, preJoin: false }
  const line = {
    roomId: "room-1",
    repairCaseId: "r-1",
    reason: "UNDECIDED" as const,
    transfer: null,
  }
  test("정산 완료 호실은 읽기 상태와 상관없이 settled", () => {
    expect(
      serverMoneyView({ status: "loading" }, { ...room, settled: true }),
    ).toEqual({ status: "settled" })
  })
  test("합류 전 기록·moneyLeft 없는 판은 화면 계산(undefined)", () => {
    expect(
      serverMoneyView(
        { status: "ready", lines: [] },
        { ...room, preJoin: true },
      ),
    ).toBeUndefined()
    expect(serverMoneyView({ status: "unavailable" }, room)).toBeUndefined()
  })
  test("읽는 중·처음 실패는 pending, 받으면 그 수리 건 ID들", () => {
    expect(serverMoneyView({ status: "loading" }, room)).toEqual({
      status: "pending",
    })
    expect(serverMoneyView({ status: "failed" }, room)).toEqual({
      status: "pending",
    })
    const view = serverMoneyView({ status: "ready", lines: [line] }, room)
    expect(view?.status === "ready" && [...view.repairIds]).toEqual(["r-1"])
  })
})
