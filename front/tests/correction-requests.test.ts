import { describe, expect, test } from "vitest"
import type { FactCorrection } from "../src/data/demo"
import {
  acceptAllRequest,
  editRequest,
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
      editRequest(
        repair,
        [],
        { title: "천장 물샘", description: "" },
        "  ",
        false,
      ),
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
        false,
      ),
    ).toMatchObject({
      body: { changes: [{ field: "description", newValue: "비 오면 새요" }] },
    })
  })

  test("부위를 바꾸면 부위 ID 연결 전이라 보내지 않아요", () => {
    expect(editRequest(repair, [], repair, "부위", true)).toHaveProperty(
      "missing",
    )
  })
})
