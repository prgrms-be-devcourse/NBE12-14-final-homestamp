import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { createDemo } from "./support/demo"
import {
  repairFromDetail,
  type RepairCaseDetailBody,
  type ServerMoney,
} from "../src/api/http-repair-view"
import { CostAgreement } from "../src/features/proposal/repair-discussions"
import { RepairPayments } from "../src/features/payment/repair-payments"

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
const show = (money: ServerMoney, onAction = vi.fn()) => {
  const { repair } = repairFromDetail(body(money))
  render(
    <CostAgreement
      repair={repair}
      room={createDemo().rooms[0]}
      role="임대인"
      readOnly={false}
      onAction={onAction}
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

test("수리비 역제안은 본 안 ID와 이견 사유를 한 요청으로 보내고 실패 시 창을 유지한다", async () => {
  const onAction = vi.fn(async () => false)
  show(
    {
      status: "AGREEMENT_WAIT",
      confirmedTotal: 50_000,
      waiting: {
        ...terms("pr1", 50_000),
        proposedBySide: "TENANT",
        availableActions: ["agree", "dispute"],
      },
      availableActions: ["payments", "proposals"],
    },
    onAction,
  )

  fireEvent.click(screen.getByRole("button", { name: "아니에요 · 다른 안" }))
  fireEvent.change(screen.getByLabelText("이유 · 필수"), {
    target: { value: "절반씩 부담하고 싶어요." },
  })
  fireEvent.click(screen.getByRole("checkbox", { name: /다른 안 제안하기/ }))
  fireEvent.change(screen.getByLabelText(/세입자 부담/), {
    target: { value: "25000" },
  })
  fireEvent.click(screen.getByRole("button", { name: "보내기" }))

  await waitFor(() =>
    expect(onAction).toHaveBeenCalledWith(
      {
        path: "/api/repair-cases/c1/proposals",
        body: {
          lines: [
            { kind: "TENANT", amount: 25000, thirdPartyLabel: null },
            { kind: "LANDLORD", amount: 25000, thirdPartyLabel: null },
          ],
          noCost: false,
          seenProposalId: "pr1",
          disputeReason: "절반씩 부담하고 싶어요.",
        },
      },
      expect.any(String),
      expect.any(Function),
    ),
  )
  expect((await screen.findByRole("alert")).textContent).toContain(
    "기록을 보내지 못했어요",
  )
  expect(
    (screen.getByLabelText("이유 · 필수") as HTMLTextAreaElement).value,
  ).toBe("절반씩 부담하고 싶어요.")
})

describe("확인 전 지불 기록이 있을 때 수리비 제안 불가 원인 안내", () => {
  const pendingPayment = {
    id: "pay1",
    payer: { kind: "TENANT" as const },
    payee: { kind: "VENDOR" as const },
    amount: 50_000,
    paidOn: "2026-11-26",
    recordedBySide: "LANDLORD" as const,
    versionNo: 1,
    response: "PENDING" as const,
    createdAt: "2026-11-26T01:00:00Z",
    availableActions: [],
  }

  test("집주인이 세입자→업체 50,000원을 등록하고 세입자가 아직 확인하지 않았으면 원인과 필요한 행동을 안내한다", () => {
    const money: ServerMoney = {
      status: "UNDECIDED",
      confirmedTotal: 0,
      payments: [pendingPayment],
      availableActions: ["payments"],
    }
    const { repair } = repairFromDetail(body(money))
    const room = createDemo().rooms[0]

    render(
      <>
        <RepairPayments
          r={repair}
          room={room}
          role="임대인"
          readOnly={false}
          onAction={vi.fn()}
          actionsOf={() => []}
          correctionActionsOf={() => []}
        />
        <CostAgreement
          repair={repair}
          room={room}
          role="임대인"
          readOnly={false}
          onAction={vi.fn()}
        />
      </>,
    )

    expect(screen.getByText(/확인된 금액 · 수리비 나누기 기준/)).toBeTruthy()
    expect(
      screen.getByText(/확인 중 · 확인되면 나누기에 들어가요/),
    ).toBeTruthy()
    expect(
      screen.getByText(
        /세입자가 위 지불 기록을 확인하면 50,000원에 대해 수리비를 제안할 수 있어요/,
      ),
    ).toBeTruthy()
  })

  test("확인해야 할 당사자(세입자) 화면에서는 위 지불 기록에서 먼저 확인해 달라고 안내한다", () => {
    const money: ServerMoney = {
      status: "UNDECIDED",
      confirmedTotal: 0,
      // 서버는 확인할 사람에게 이 지불의 respond를 줘요
      payments: [{ ...pendingPayment, availableActions: ["respond"] }],
      availableActions: ["payments"],
    }
    const { repair } = repairFromDetail(body(money))

    render(
      <CostAgreement
        repair={repair}
        room={createDemo().rooms[0]}
        role="임차인"
        readOnly={false}
        onAction={vi.fn()}
      />,
    )

    expect(
      screen.getByText(
        /위 지불 기록에서 먼저 확인해 주시면 50,000원에 대해 수리비를 제안할 수 있어요/,
      ),
    ).toBeTruthy()
  })

  test("공유를 그만둬 서버가 respond를 주지 않으면 '먼저 확인해 주시면'으로 보내지 않는다(막다른 안내 없음)", () => {
    const money: ServerMoney = {
      status: "UNDECIDED",
      confirmedTotal: 0,
      payments: [pendingPayment],
      availableActions: [],
    }
    const { repair } = repairFromDetail(body(money))

    render(
      <CostAgreement
        repair={repair}
        room={createDemo().rooms[0]}
        role="임차인"
        readOnly={false}
        onAction={vi.fn()}
      />,
    )

    expect(screen.queryByText(/위 지불 기록에서 먼저 확인해 주시면/)).toBeNull()
  })

  test("지불 기록이 아예 없을 때 비용 부담 제안을 열면 먼저 지불을 기록하고 확인받아야 한다고 안내한다", async () => {
    const onAction = vi.fn()
    show(
      {
        status: "UNDECIDED",
        confirmedTotal: 0,
        payments: [],
        availableActions: ["payments", "proposals"],
      },
      onAction,
    )
    expect(
      screen.getByText(/지불 기록을 먼저 등록하고 확인을 받으면/),
    ).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: "수리비 제안" }))
    fireEvent.change(screen.getByLabelText("전체 금액 (원)"), {
      target: { value: "50000" },
    })
    fireEvent.click(screen.getByRole("button", { name: "제안 보내기" }))

    expect(
      await screen.findByText(
        /먼저 위에서 지불을 기록하고 상대 확인을 받은 뒤 부담을 제안할 수 있어요/,
      ),
    ).toBeTruthy()
    expect(onAction).not.toHaveBeenCalled()
  })
})
