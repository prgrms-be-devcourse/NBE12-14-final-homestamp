import { render, screen } from "@testing-library/react"
import { expect, test } from "vitest"
import { RepairCandidates } from "../src/features/settlement/repair-candidates"
import { type Repair } from "../src/data/demo"
import { createDemo } from "./support/demo"

// 정산 화면의 수리 건 후보(SET-2a, #487): 서버가 센 후보가 있으면 화면이 다시 계산하지 않아요
const repair = (patch: Partial<Repair>): Repair => ({
  ...structuredClone(createDemo().repairs[0]),
  ...patch,
})

test("서버 후보의 금액과 방향을 그대로 보이고, 화면 계산은 쓰지 않아요", () => {
  render(
    <RepairCandidates
      repairs={[
        repair({ id: "r-1", title: "욕실 누수" }),
        repair({ id: "r-2", title: "보일러 고장" }),
      ]}
      settlements={[]}
      role="임차인"
      readOnly
      onOpen={() => {}}
      onAct={() => {}}
      serverCandidates={[
        { repairId: "r-1", amount: 65_000, from: "임대인", owedTo: "임차인" },
      ]}
    />,
  )
  expect(screen.getByText(/수리 건에서 온 후보/)).toBeTruthy()
  expect(screen.getAllByText("욕실 누수").length).toBeGreaterThan(0)
  expect(screen.getByText(/\+65,000원 · 임대인 → 임차인/)).toBeTruthy()
  expect(screen.queryByText(/보일러 고장 ·/)).toBeNull()
})

test("서버 후보가 비어 있으면 후보 줄이 없어요", () => {
  render(
    <RepairCandidates
      repairs={[repair({ id: "r-1", title: "욕실 누수" })]}
      settlements={[]}
      role="임차인"
      readOnly
      onOpen={() => {}}
      onAct={() => {}}
      serverCandidates={[]}
    />,
  )
  expect(screen.queryByText(/수리 건에서 온 후보/)).toBeNull()
})

test("[넣기]는 서버 정산 ID로 수리 건만 보내요(금액·방향은 서버가 정함, #513)", () => {
  const sent: unknown[] = []
  render(
    <RepairCandidates
      repairs={[repair({ id: "r-1", title: "욕실 누수" })]}
      settlements={[]}
      role="임차인"
      readOnly={false}
      onOpen={() => {}}
      onAct={(request) => sent.push(request)}
      serverCandidates={[
        { repairId: "r-1", amount: 65_000, from: "임대인", owedTo: "임차인" },
      ]}
      settlementId="s-server"
    />,
  )
  screen.getByRole("button", { name: "넣기" }).click()
  expect(sent).toEqual([
    expect.objectContaining({
      path: "/api/settlements/s-server/items",
      body: { repairCaseId: "r-1" },
    }),
  ])
})
