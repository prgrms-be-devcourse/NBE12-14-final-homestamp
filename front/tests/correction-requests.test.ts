import { describe, expect, test } from "vitest"
import type { FactCorrection } from "../src/data/demo"
import {
  acceptAllRequest,
  editRequest,
  evidenceRequest,
  paymentEditRequest,
  respondRequest,
  resubmitRequest,
} from "../src/features/repair/correction-requests"

// 수리 건 고친 내용 요청은 06 4-6 고치기 줄의 본문 모양으로 만들어요(#345)
const c = (patch: Partial<FactCorrection<string>>): FactCorrection<string> => ({
  id: "x",
  by: "임차인",
  field: "제목",
  from: "옛 제목",
  to: "새 제목",
  reason: "오타",
  at: "2026-11-26T01:00:00Z",
  status: "확인 대기",
  ...patch,
})

describe("고친 내용 응답", () => {
  test("맞아요·보류·이견 모두 본 앞모습 번호를 보내고, 사유는 보류·이견만", () => {
    expect(respondRequest("x", "ACK", 3)).toEqual({
      path: "/api/corrections/x/respond",
      body: { answer: "ACK", seenVersionNo: 3 },
    })
    expect(respondRequest("x", "DISPUTE", 3, "사실과 달라요")).toEqual({
      path: "/api/corrections/x/respond",
      body: { answer: "DISPUTE", reason: "사실과 달라요", seenVersionNo: 3 },
    })
  })
})

describe("사진 더해서 다시 요청", () => {
  test("{description, uploadTickets}이고, 사진은 보내기 전에 업로드 표로 올려요", () => {
    expect(
      resubmitRequest("x", { text: " 물 자국이에요 ", photos: [] }),
    ).toEqual({
      path: "/api/corrections/x/resubmit",
      body: { description: "물 자국이에요", uploadTickets: [] },
    })
    // 사진이 있으면 본문에 uploadTickets를 넣지 않고 사진과 함께 넘겨요(http-records가 올린 뒤 채움)
    expect(resubmitRequest("x", { text: "", photos: ["data:a"] })).toEqual({
      path: "/api/corrections/x/resubmit",
      body: { description: null },
      photos: ["data:a"],
    })
  })
})

describe("모두 확인", () => {
  test("화면에 보인, 내가 답할 확인 전 고친 내용만 보내요", () => {
    const list = [
      c({ id: "a" }),
      c({ id: "b", field: "설명" }),
      c({ id: "mine", by: "임대인" }),
      c({ id: "done", status: "반영" }),
    ]
    expect(acceptAllRequest("r1", list, "임대인", 4)).toEqual({
      path: "/api/corrections/accept-all",
      body: {
        targetKind: "REPAIR_CASE",
        targetId: "r1",
        seenVersionNo: 4,
        correctionIds: ["a", "b"],
      },
    })
  })
})

describe("고치기", () => {
  const repair = { id: "r1", title: "천장 누수", description: "" }

  test("바꾼 칸만 changes로, 사유가 없으면 null", () => {
    expect(
      editRequest(repair, [], { title: "천장 물샘", description: "" }, "  "),
    ).toEqual({
      path: "/api/corrections",
      body: {
        targetKind: "REPAIR_CASE",
        targetId: "r1",
        changes: [{ field: "title", newValue: "천장 물샘" }],
        reason: null,
      },
    })
  })

  test("확인 전 고친 내용이 채워져 있으면 그 값과 비교해요(그대로 두면 다시 보내지 않음)", () => {
    const list = [c({ field: "제목", to: "천장 물샘" })]
    expect(
      editRequest(
        repair,
        list,
        { title: "천장 물샘", description: "비 오면 새요" },
        "설명 더함",
      ),
    ).toMatchObject({
      body: { changes: [{ field: "description", newValue: "비 오면 새요" }] },
    })
  })

  test("부위는 서버 ID로 보내고 확인 대기 중인 같은 부위는 다시 보내지 않아요", () => {
    const waiting = [c({ field: "부위", toPartId: "pending-part" })]
    expect(
      editRequest(repair, waiting, { ...repair, roomPartId: "part-2" }, "부위"),
    ).toMatchObject({
      body: { changes: [{ field: "roomPartId", newValue: "part-2" }] },
    })
    expect(
      editRequest(
        repair,
        waiting,
        { ...repair, roomPartId: "pending-part" },
        "",
      ),
    ).toMatchObject({
      body: { changes: [] },
    })
  })
})

describe("지불 고치기·보충(06 4-6, MONEY-2b, #668)", () => {
  const pay = { id: "pay1", amount: 50000, paidOn: "2026-11-26" }

  test("고치기는 targetKind PAYMENT로 바꾼 칸(amount·paidOn)만 보내요", () => {
    expect(
      paymentEditRequest(
        pay,
        [],
        { amount: 45000, paidOn: "2026-11-26" },
        " 영수증 다시 봤어요 ",
      ),
    ).toEqual({
      path: "/api/corrections",
      body: {
        targetKind: "PAYMENT",
        targetId: "pay1",
        changes: [{ field: "amount", newValue: 45000 }],
        reason: "영수증 다시 봤어요",
      },
    })
    expect(
      paymentEditRequest(pay, [], { amount: 50000, paidOn: "2026-11-25" }, ""),
    ).toMatchObject({
      body: {
        changes: [{ field: "paidOn", newValue: "2026-11-25" }],
        reason: null,
      },
    })
  })

  test("확인 전 고친 내용이 있으면 그 값에서 바뀐 칸만 보내요", () => {
    const list = [
      c({ field: "금액", from: "50000", to: "45000" }) as FactCorrection<
        string | number
      >,
    ]
    expect(
      paymentEditRequest(
        pay,
        list,
        { amount: 45000, paidOn: "2026-11-24" },
        "날짜도",
      ),
    ).toMatchObject({
      body: { changes: [{ field: "paidOn", newValue: "2026-11-24" }] },
    })
  })

  test("보충은 다시 요청과 같은 {description, uploadTickets}이에요", () => {
    expect(
      evidenceRequest("/api/payments/pay1/supplement", {
        text: " 영수증 원본이에요 ",
        photos: [],
      }),
    ).toEqual({
      path: "/api/payments/pay1/supplement",
      body: { description: "영수증 원본이에요", uploadTickets: [] },
    })
    expect(
      evidenceRequest("/api/payments/pay1/supplement", {
        text: "",
        photos: ["data:image/png;base64,AA"],
      }),
    ).toEqual({
      path: "/api/payments/pay1/supplement",
      body: { description: null },
      photos: ["data:image/png;base64,AA"],
    })
  })

  test("모두 확인은 지불 ID와 지불 판 번호로 보내요", () => {
    expect(
      acceptAllRequest(
        "pay1",
        [c({ id: "f1", by: "임차인" }), c({ id: "f2", by: "임대인" })],
        "임대인",
        4,
        "PAYMENT",
      ),
    ).toEqual({
      path: "/api/corrections/accept-all",
      body: {
        targetKind: "PAYMENT",
        targetId: "pay1",
        seenVersionNo: 4,
        correctionIds: ["f1"],
      },
    })
  })
})
