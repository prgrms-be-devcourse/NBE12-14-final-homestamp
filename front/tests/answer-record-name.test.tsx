import { render, screen } from "@testing-library/react"
import { expect, it } from "vitest"
import { ApiProvider } from "@/api"
import { createHttpApi } from "@/api/http-api"
import { HomeConfirmCard } from "@/components/common/confirm-card"
import { answerRecordName } from "@/lib/answer-cards"
import { fakeServer } from "./support/fake-server"

// UX 후보 2: 확인할 일 줄에 어느 기록인지(하자 제목) 붙여요. 홈 목록에는 제목이 없어 받아 둔 수리 건에서만 찾아요
const repairs = [
  { id: "repair-1", title: "수전에서 물이 새요" },
  { id: "repair-2", title: "현관문 손잡이 흔들림" },
]

it("대상이 수리 건이면 그 건, 진행 기록·지불처럼 수리 건에 속하면 부모 수리 건의 제목을 쓴다", () => {
  expect(
    answerRecordName(
      { targetKind: "REPAIR_CASE", targetId: "repair-1" },
      repairs,
    ),
  ).toBe("수전에서 물이 새요")
  expect(
    answerRecordName(
      { targetKind: "PAYMENT", targetId: "pay-1", recordId: "repair-2" },
      repairs,
    ),
  ).toBe("현관문 손잡이 흔들림")
  // 받아 두지 않은 건·수리 건이 아닌 대상(점검·호실)은 이름 없이 종류만
  expect(
    answerRecordName({ targetKind: "REPAIR_CASE", targetId: "x" }, repairs),
  ).toBeUndefined()
  expect(
    answerRecordName(
      { targetKind: "ROOM_RECORD", targetId: "room-a" },
      repairs,
    ),
  ).toBeUndefined()
})

it("홈 확인할 일 줄은 종류 이름 뒤에 기록 이름을 붙이고, 못 찾으면 종류 이름만 둔다", async () => {
  const server = fakeServer((method, path) => {
    if (method === "GET" && path === "/api/me/home")
      return {
        rooms: { items: [{ id: "room-a", alias: "302호" }] },
        toAnswer: [
          ["req-a", "DEFECT_CONFIRM", "REPAIR_CASE", "repair-1"],
          ["req-b", "CLOSE_CONFIRM", "REPAIR_CASE", "repair-2"],
          ["req-c", "END_REQUEST", "ROOM_RECORD", "room-a"],
        ].map(([requestId, kind, targetKind, id]) => ({
          requestId,
          roomRecordId: "room-a",
          kind,
          target: { kind: targetKind, id },
          status: "WAITING",
          openedAt: "2026-12-01T00:00:00Z",
        })),
      }
    if (method === "POST") return { viewed: 0 }
  })
  render(
    <ApiProvider api={createHttpApi(server.request)}>
      <HomeConfirmCard
        accountId="account"
        onOpenRecord={() => {}}
        recordName={(c) => answerRecordName(c, repairs)}
      />
    </ApiProvider>,
  )
  expect(await screen.findByText("하자 확인 · 수전에서 물이 새요")).toBeTruthy()
  expect(screen.getByText("종료 확인 · 현관문 손잡이 흔들림")).toBeTruthy()
  expect(screen.getByText("거주 종료 확인")).toBeTruthy()
})
