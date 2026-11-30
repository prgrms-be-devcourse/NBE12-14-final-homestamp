import { expect, test } from "vitest"
import { createDemo, type Room } from "../src/data/demo"
import { roomAvailableActions } from "../src/api/mock/room-actions"

// 호실 기록(S-06) 버튼은 서버가 준 행동 목록을 따른다(06 4장 GET /api/rooms/{id})
const room = (patch: Partial<Room> = {}): Room => ({
  ...structuredClone(createDemo().rooms[0]),
  status: "거주 중",
  connection: "연결됨",
  creator: "임차인",
  endRequested: false,
  endWait: undefined,
  ...patch,
})

test("초대는 호실을 만든 쪽이 상대와 연결되기 전에만 한다", () => {
  expect(roomAvailableActions(room(), "임차인")).not.toContain("invite")
  const before = room({ connection: "연결 전" })
  expect(roomAvailableActions(before, "임차인")).toContain("invite")
  expect(roomAvailableActions(before, "임대인")).not.toContain("invite")
})

test("거주 종료: 집주인이 요청하면 세입자는 맞아요·아직 살고 있어요로 답하고, 미확인이어도 집주인 버튼은 없다(서버 작업자 몫)", () => {
  const asked = room({ endRequested: true })
  expect(roomAvailableActions(asked, "임차인")).toEqual(
    expect.arrayContaining(["move-out-confirm", "move-out-reject"]),
  )
  expect(roomAvailableActions(asked, "임대인")).not.toContain("move-out")
  // 미확인 뒤 적용은 버튼이 아니라 서버가 해요(03 A, #370 A-10)
  expect(
    roomAvailableActions({ ...asked, endWait: "미확인" }, "임대인"),
  ).toEqual(expect.not.arrayContaining(["move-out"]))
})

test("거주가 끝났거나 읽기 전용이면 하자 등록·거주 종료가 없다", () => {
  expect(
    roomAvailableActions(room({ status: "거주 종료" }), "임차인"),
  ).not.toContain("repair-cases")
  expect(roomAvailableActions(room(), "임차인", { readOnly: true })).toEqual([])
})

test("부위 바꾸기(parts)는 거주 종료 뒤에도 되고, 정산 완료·합류 전 기록(읽기 전용)에서는 없다(#456)", () => {
  expect(roomAvailableActions(room(), "임차인")).toContain("parts")
  expect(roomAvailableActions(room(), "임대인")).toContain("parts")
  expect(
    roomAvailableActions(room({ status: "거주 종료" }), "임차인"),
  ).toContain("parts")
  expect(
    roomAvailableActions(room(), "임차인", { readOnly: true }),
  ).not.toContain("parts")
})

test("초대됨·거절됨 자리는 invite가 아니라 번호 고쳐 다시 초대(counterpart-phone)이고, 만든 쪽·거주 중에만 있다(06 4-3, #430)", () => {
  for (const connection of ["초대됨", "거절됨"] as const) {
    const invited = room({ connection, phone: "01033334444" })
    expect(roomAvailableActions(invited, "임차인")).toContain(
      "counterpart-phone",
    )
    expect(roomAvailableActions(invited, "임차인")).not.toContain("invite")
    expect(roomAvailableActions(invited, "임대인")).not.toContain(
      "counterpart-phone",
    )
    expect(
      roomAvailableActions({ ...invited, status: "거주 종료" }, "임차인"),
    ).not.toContain("counterpart-phone")
  }
  // 연결 전(번호만 포함)은 invite만이고 번호는 초대 창에서 바꿔요
  const before = room({ connection: "연결 전", phone: "01033334444" })
  expect(roomAvailableActions(before, "임차인")).not.toContain(
    "counterpart-phone",
  )
})
