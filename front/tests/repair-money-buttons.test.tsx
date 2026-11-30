import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import { createDemo } from "../src/data/demo"
import {
  repairFromDetail,
  type RepairCaseDetailBody,
  type ServerMoney,
} from "../src/api/http-repair-view"
import { CostAgreement } from "../src/features/proposal/repair-discussions"

// 서버 수리비 칸(06 4-6 money)으로 그린 부담 제안 버튼·이력의 말
const body = (money: ServerMoney): RepairCaseDetailBody => ({
  id: "c1",
  roomRecordId: "r1",
  mySide: "LANDLORD",
  registeredBy: "TENANT",
  status: "IN_PROGRESS",
  closeRequestedBy: null,
  closedBy: null,
  closeObjection: null,
  solo: false,
  createdAt: "2026-11-25T16:30:00Z",
  asOf: null,
  content: {
    no: 1,
    roomPartId: "p1",
    partName: "세면대",
    title: "수전에서 물이 새요",
    description: null,
  },
  defect: { ack: "ACK", nextRerequestAt: null },
  money,
  photos: [],
  causeNotes: [],
  progressNotes: [],
  availableActions: [],
})
const terms = (proposalId: string, amount: number) => ({
  proposalId,
  lines: [{ kind: "LANDLORD" as const, amount }],
  noCost: false,
  proposedBySide: "LANDLORD" as const,
  proposedAt: "2026-11-26T00:00:00Z",
})
const show = (money: ServerMoney) => {
  const { repair } = repairFromDetail(body(money))
  render(
    <CostAgreement
      repair={repair}
      room={createDemo().rooms[0]}
      role="임대인"
      readOnly={false}
      onAction={vi.fn()}
    />,
  )
}

describe("서버 수리비 칸의 버튼과 이력", () => {
  test("합의 뒤 내 바꾸자는 안이 기다리면 제안 버튼은 [바꾸기]예요(그 안을 바꿔요)", () => {
    show({
      status: "AGREED",
      confirmedTotal: 50000,
      payments: [],
      agreed: terms("pr0", 50000),
      waiting: {
        ...terms("pr1", 50000),
        round: 1,
        availableActions: ["withdraw"],
      },
      availableActions: ["payments", "proposals"],
    })
    expect(screen.getByRole("button", { name: "바꾸기" })).toBeTruthy()
    expect(
      screen.queryByRole("button", { name: "바꾸자는 새 제안" }),
    ).toBeNull()
  })

  test("기다리는 안이 없는 합의면 [바꾸자는 새 제안]이에요", () => {
    show({
      status: "AGREED",
      confirmedTotal: 50000,
      payments: [],
      agreed: terms("pr0", 50000),
      availableActions: ["payments", "proposals"],
    })
    expect(
      screen.getByRole("button", { name: "바꾸자는 새 제안" }),
    ).toBeTruthy()
  })

  test("미정 뒤 마지막 안은 거둠이 아니라 닫힘으로 보여요", () => {
    show({
      status: "UNDECIDED",
      confirmedTotal: 60000,
      payments: [],
      last: terms("pr1", 50000),
      availableActions: ["payments", "proposals"],
    })
    fireEvent.click(screen.getByText("이전 제안"))
    expect(screen.queryByText(/거둠/)).toBeNull()
    expect(screen.getByText(/닫힘/)).toBeTruthy()
  })
})
