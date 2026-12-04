import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { expect, test, vi } from "vitest"
import { RoomFinancials } from "../src/features/settlement/room-financials"
import { httpAvailableActions } from "../src/api/http-available-actions"
import { settlementFromDetail } from "../src/api/http-settlement-view"
import type { RecordRequest } from "../src/api/records"
import type { Role, Room } from "../src/data/demo"

// 정산 송금(SET-4)을 서버 값으로 보여 주는 화면(#442). 합계·상태·[받았어요]·[받았어요(혼자)]
const room: Room = {
  id: "302",
  name: "302호",
  address: "연남동",
  since: "2026-03-01",
  status: "거주 종료",
  connection: "연결됨",
  received: false,
}
const base = {
  direction: "REFUND" as const,
  recordedBySide: "LANDLORD" as const,
  paidOn: "2026-11-27",
  versionNo: 4,
  confirmedAmount: null,
  sameAsTransferId: null,
  receiptConfirmedAt: null,
  createdAt: "2026-11-27T01:00:00Z",
  corrections: [],
}
type DetailBody = Parameters<typeof settlementFromDetail>[0]
const serverOf = (
  transfers: DetailBody["transfers"],
  over: Partial<DetailBody> = {},
) =>
  settlementFromDetail({
    id: "s1",
    roomRecordId: "302",
    mySide: "TENANT",
    depositStatus: "AGREED",
    snapshotNo: 7,
    createdAt: "2026-11-27T00:00:00Z",
    unansweredForMe: 0,
    finishRequestedBy: null,
    availableActions: ["transfers"],
    transfers,
    confirmedRefund: 10_000_000,
    confirmedExtra: 0,
    ...over,
  })
function view(role: Role, server: ReturnType<typeof serverOf>) {
  const onAction = vi.fn<(r: RecordRequest, text: string) => void>()
  render(
    <RoomFinancials
      room={room}
      role={role}
      items={[]}
      onAction={onAction}
      onAdd={() => {}}
      actions={httpAvailableActions.settlement(
        { ...room, settlement: server },
        role,
      )}
      itemActionsOf={() => []}
      transferActionsOf={(t) => httpAvailableActions.transfer(t, role)}
      server={server}
    />,
  )
  return onAction
}

test("합계는 서버가 센 확인된 송금이고, 상태는 기록한 측과 답으로 보여요", () => {
  view(
    "임차인",
    serverOf([
      {
        ...base,
        id: "t-1",
        amount: 10_000_000,
        response: "ACK",
        availableActions: [],
      },
      {
        ...base,
        id: "t-2",
        direction: "EXTRA",
        recordedBySide: "LANDLORD",
        amount: 30_000,
        response: "PENDING",
        availableActions: [],
      },
    ]),
  )
  expect(screen.getByText("10,000,000원")).toBeTruthy()
  expect(screen.getByText("세입자 받았어요")).toBeTruthy()
  // 집주인이 남긴 추가 송금 = 받은 쪽 기록([받았어요(혼자)]): 보낸 쪽(세입자) 확인 기다림
  expect(screen.getByText("세입자 확인 기다림")).toBeTruthy()
  // 보증금·정산 항목이 없는 서버 정산은 0원 기준 계산 금액·차액을 실제 값처럼 보이지 않아요(#453 리뷰)
  expect(screen.queryByText("차액")).toBeNull()
  expect(screen.getByText(/계산한 금액을 보여 드리지 않아요/)).toBeTruthy()
})

const sheet = (over: Partial<NonNullable<DetailBody["sheet"]>> = {}) => ({
  agreedItemIds: [],
  pendingItemIds: [],
  undecidedRepairCaseIds: [],
  disputeItemIds: [],
  calculatedAmount: null,
  referenceAmount: null,
  openDeduct: 0,
  openAdd: 0,
  ...over,
})

test("SET-3a 서버가 센 계산 금액을 보이고 차액은 확인된 송금으로 센다", () => {
  view(
    "임차인",
    serverOf([], {
      confirmedRefund: 10_000_000,
      sheet: sheet({ calculatedAmount: 10_065_000 }),
    }),
  )
  expect(screen.getByText("10,065,000원")).toBeTruthy()
  expect(screen.getByText("차액")).toBeTruthy()
  expect(screen.getByText("65,000원")).toBeTruthy()
})

test("SET-1a 보증금 확인 전이면 참고값을 보이고 그렇다고 적는다", () => {
  view(
    "임차인",
    serverOf([], {
      depositStatus: "PENDING",
      confirmedRefund: 0,
      sheet: sheet({ referenceAmount: 9_500_000 }),
    }),
  )
  expect(screen.getAllByText("9,500,000원").length).toBeGreaterThan(0)
  expect(screen.getByText(/보증금 확인 전 기준 참고값/)).toBeTruthy()
})

test("돈이 정해지지 않은 수리 건은 확인 대기 칸과 정해지지 않은 금액에 금액 미정으로 보여요", () => {
  render(
    <RoomFinancials
      room={room}
      role="임차인"
      items={[]}
      onAction={() => {}}
      onAdd={() => {}}
      actions={[]}
      itemActionsOf={() => []}
      transferActionsOf={() => []}
      server={serverOf([], {
        sheet: sheet({
          undecidedRepairCaseIds: ["r-1"],
          calculatedAmount: 10_000_000,
        }),
      })}
      repairTitleOf={(id) => (id === "r-1" ? "욕실 누수" : "?")}
    />,
  )
  expect(screen.getAllByText("욕실 누수")).toHaveLength(2)
  expect(screen.getAllByText("금액 미정")).toHaveLength(2)
  expect(screen.getByText(/확인 대기·이견 1건/)).toBeTruthy()
})

test("서버 정산에서 끝내기를 제안한 측에게는 상대 확인을 기다린다고 보여요(finishRequestedBy, #453 리뷰)", () => {
  view(
    "임대인",
    serverOf([], {
      finishRequestedBy: "LANDLORD",
      availableActions: ["finish-alone"],
    }),
  )
  expect(screen.getByText(/상대의 정산 끝내기 확인을 기다려요/)).toBeTruthy()
  expect(screen.getByText(/혼자 끝낼 수 있어요/)).toBeTruthy()
})

test("서버 정산에서 끝내기 요청을 받은 측에게는 기다림 안내를 보이지 않아요", () => {
  view(
    "임차인",
    serverOf([], {
      finishRequestedBy: "LANDLORD",
      availableActions: ["finish-confirm", "finish-not-yet"],
    }),
  )
  expect(screen.queryByText(/상대의 정산 끝내기 확인을 기다려요/)).toBeNull()
})

test("서버 정산의 송금 기록 창은 금액을 미리 채우지 않고 방향은 반환으로 열어요", () => {
  view("임대인", serverOf([]))
  fireEvent.click(screen.getByRole("button", { name: "반환·수령 기록 추가" }))
  const amountInput = document.getElementById(
    "financial-amount",
  ) as HTMLInputElement
  expect(amountInput.value === "" || amountInput.value === "0").toBe(true)
  expect(screen.getByRole("combobox").textContent).toContain("반환")
})

test("보낸 쪽 기록에는 받은 쪽이 [받았어요]로 답하고, 본 판 번호를 보내요", async () => {
  const onAction = view(
    "임차인",
    serverOf([
      {
        ...base,
        id: "t-1",
        amount: 9_845_000,
        response: "PENDING",
        availableActions: ["respond"],
      },
    ]),
  )
  // 합계 칸의 "받았는지 확인 중"과 송금 줄의 상태 두 곳
  expect(screen.getAllByText("받았는지 확인 중")).toHaveLength(2)
  fireEvent.click(screen.getByRole("button", { name: "받았어요" }))
  fireEvent.click(screen.getByRole("button", { name: "받았어요 확인" }))
  await waitFor(() =>
    expect(onAction.mock.calls[0][0]).toEqual({
      path: "/api/settlement-transfers/t-1/respond",
      body: { answer: "ACK", seenVersionNo: 4 },
    }),
  )
})

test("금액이 달라요로 답한 받은 쪽은 [받았어요(혼자)]로 받은 금액을 묶어 적어요(SET-4e)", () => {
  const onAction = view(
    "임차인",
    serverOf([
      {
        ...base,
        id: "t-1",
        amount: 9_845_000,
        response: "DISPUTE",
        availableActions: ["respond"],
      },
    ]),
  )
  expect(screen.getByText("세입자: 금액이 달라요")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "받았어요(혼자)" }))
  fireEvent.change(screen.getByLabelText("금액 (원)"), {
    target: { value: "9,800,000" },
  })
  fireEvent.change(screen.getByLabelText("받은 날짜"), {
    target: { value: "2026-11-26" },
  })
  fireEvent.click(screen.getByRole("button", { name: "사실 기록 남기기" }))
  expect(onAction.mock.calls[0][0]).toEqual({
    path: "/api/settlements/s1/transfers",
    body: {
      direction: "REFUND",
      amount: 9_800_000,
      paidOn: "2026-11-26",
      sameAsTransferId: "t-1",
    },
  })
})

test("묶어 적은 받은 금액은 보낸 쪽 기록 아래에 함께 보이고 다시 적을 수 없어요", () => {
  view(
    "임차인",
    serverOf([
      {
        ...base,
        id: "t-1",
        amount: 9_845_000,
        response: "DISPUTE",
        availableActions: ["respond"],
      },
      {
        ...base,
        id: "t-2",
        recordedBySide: "TENANT",
        amount: 9_800_000,
        response: "PENDING",
        sameAsTransferId: "t-1",
        availableActions: [],
      },
    ]),
  )
  expect(screen.getByText(/받은 금액 9,800,000원\(세입자 기록\)/)).toBeTruthy()
  expect(screen.getByText("집주인 확인 기다림")).toBeTruthy()
  expect(screen.queryByRole("button", { name: "받았어요(혼자)" })).toBeNull()
})

// 송금 [고치기](SET-4c·4d, 06 4-6 POST /api/corrections). 서버가 송금에 corrections를 줄 때만 그려요
test("서버가 송금에 corrections를 주면 [고치기]를 그리고, 바꾼 칸만 SETTLEMENT_TRANSFER로 보내요", () => {
  const onAction = view(
    "임대인",
    serverOf(
      [
        {
          ...base,
          id: "t-1",
          amount: 9_485_000,
          response: "PENDING",
          availableActions: ["corrections"],
        },
      ],
      { mySide: "LANDLORD" },
    ),
  )
  fireEvent.click(screen.getByRole("button", { name: "고치기" }))
  fireEvent.change(screen.getByLabelText("금액 (원)"), {
    target: { value: "9,845,000" },
  })
  fireEvent.click(
    screen
      .getAllByRole("button", { name: "고치기" })
      .find((b) => b.getAttribute("type") === "submit")!,
  )
  expect(onAction.mock.calls[0][0]).toMatchObject({
    path: "/api/corrections",
    body: {
      targetKind: "SETTLEMENT_TRANSFER",
      targetId: "t-1",
      changes: [{ field: "amount", newValue: 9_845_000 }],
      reason: null,
    },
  })
})

test("서버가 corrections를 주지 않으면 [고치기]를 그리지 않아요", () => {
  view(
    "임차인",
    serverOf([
      {
        ...base,
        id: "t-1",
        amount: 9_485_000,
        response: "PENDING",
        availableActions: ["respond"],
      },
    ]),
  )
  expect(screen.queryByRole("button", { name: "고치기" })).toBeNull()
})

test("송금의 고친 내용은 확인 기다림으로 보이고, 서버가 행동을 주지 않으면 답 버튼이 없어요", () => {
  view(
    "임차인",
    serverOf([
      {
        ...base,
        id: "t-1",
        amount: 9_845_000,
        confirmedAmount: 9_845_000,
        response: "ACK",
        corrections: [
          {
            id: "c-1",
            field: "amount",
            newValue: 9_485_000,
            requestedBySide: "LANDLORD",
            reason: "잘못 적었어요",
            status: "WAITING",
            answer: "PENDING",
            answerReason: null,
            answeredAt: null,
            closedReason: null,
            createdAt: "2026-11-28T01:00:00Z",
          },
        ],
        availableActions: [],
      },
    ]),
  )
  // 고친 내용 상자(접힌 상태): 고치기 요청 · 금액 변경 · 지금 상태
  expect(screen.getByText("고치기 요청")).toBeTruthy()
  expect(screen.getByText("금액 변경")).toBeTruthy()
  expect(screen.queryByText("내 확인 필요")).toBeNull()
  fireEvent.click(screen.getByText("고치기 요청"))
  expect(screen.getByText(/잘못 적었어요/)).toBeTruthy()
  expect(screen.queryByRole("button", { name: /맞아요/ })).toBeNull()
  expect(screen.queryByRole("button", { name: /거두기/ })).toBeNull()
})

// 서버가 고친 내용마다 행동을 주면(#738) 정산 화면에서 답해요. 응답에는 송금의 지금 판 번호를 함께 보내요
test("송금 고친 내용에 서버가 respond를 주면 [맞아요]로 답하고, 송금 판 번호를 함께 보내요", async () => {
  const server = serverOf([
    {
      ...base,
      id: "t-1",
      amount: 9_845_000,
      confirmedAmount: 9_845_000,
      response: "ACK",
      corrections: [
        {
          id: "c-1",
          field: "amount",
          newValue: 9_485_000,
          requestedBySide: "LANDLORD",
          reason: "잘못 적었어요",
          status: "WAITING",
          answer: "PENDING",
          answerReason: null,
          answeredAt: null,
          closedReason: null,
          createdAt: "2026-11-28T01:00:00Z",
          availableActions: ["respond"],
        },
      ],
      availableActions: [],
    },
  ])
  const onAction = vi.fn<(r: RecordRequest, text: string) => void>()
  render(
    <RoomFinancials
      room={room}
      role="임차인"
      items={[]}
      onAction={onAction}
      onAdd={() => {}}
      actions={[]}
      itemActionsOf={() => []}
      transferActionsOf={(t) => httpAvailableActions.transfer(t, "임차인")}
      correctionActionsOf={(c, list) =>
        httpAvailableActions.correction(c, "임차인", list)
      }
      server={server}
    />,
  )
  expect(screen.getByText("내 확인 필요")).toBeTruthy()
  fireEvent.click(screen.getByText("고치기 요청"))
  fireEvent.click(screen.getByRole("button", { name: "맞아요" }))
  fireEvent.click(screen.getByRole("button", { name: "맞아요 확인" }))
  await waitFor(() =>
    expect(onAction.mock.calls[0][0]).toMatchObject({
      path: "/api/corrections/c-1/respond",
      body: { answer: "ACK", seenVersionNo: 4 },
    }),
  )
})

// 송금은 사진을 받지 않아요(서버 VALIDATION_FAILED). [다시 요청] 창은 처음부터 사진 칸 없이 설명만 받아요(#744 리뷰)
test("송금 고친 내용의 다시 요청은 '설명 더해서 다시 요청'이고 사진 칸 없이 설명만 보내요", () => {
  const server = serverOf(
    [
      {
        ...base,
        id: "t-1",
        amount: 9_845_000,
        confirmedAmount: 9_845_000,
        response: "ACK",
        corrections: [
          {
            id: "c-1",
            field: "amount",
            newValue: 9_485_000,
            requestedBySide: "LANDLORD",
            reason: "잘못 적었어요",
            status: "REJECTED",
            answer: "DISPUTE",
            answerReason: "받은 건 맞아요",
            answeredAt: "2026-11-28T02:00:00Z",
            closedReason: null,
            createdAt: "2026-11-28T01:00:00Z",
            availableActions: ["resubmit"],
          },
        ],
        availableActions: ["corrections"],
      },
    ],
    { mySide: "LANDLORD" },
  )
  const onAction = vi.fn<(r: RecordRequest, text: string) => void>()
  render(
    <RoomFinancials
      room={room}
      role="임대인"
      items={[]}
      onAction={onAction}
      onAdd={() => {}}
      actions={[]}
      itemActionsOf={() => []}
      transferActionsOf={(t) => httpAvailableActions.transfer(t, "임대인")}
      correctionActionsOf={(c, list) =>
        httpAvailableActions.correction(c, "임대인", list)
      }
      server={server}
    />,
  )
  expect(
    screen.queryByRole("button", { name: "사진 더해서 다시 요청" }),
  ).toBeNull()
  fireEvent.click(screen.getByRole("button", { name: "설명 더해서 다시 요청" }))
  expect(screen.queryByLabelText("사진 더하기")).toBeNull()
  fireEvent.change(screen.getByLabelText("보충 설명"), {
    target: { value: "통장 내역을 다시 봤어요" },
  })
  fireEvent.click(screen.getByRole("button", { name: "다시 확인 요청" }))
  return waitFor(() =>
    expect(onAction.mock.calls[0][0]).toMatchObject({
      path: "/api/corrections/c-1/resubmit",
      body: { description: "통장 내역을 다시 봤어요", uploadTickets: [] },
    }),
  )
})
test("정산 항목의 다른 안은 같은 항목에 본 안 ID와 이견 사유를 함께 보낸다", async () => {
  const server = serverOf([], {
    items: [
      {
        id: "wall",
        source: "MANUAL",
        repairCaseId: null,
        category: "도배",
        status: "PENDING",
        agreed: null,
        last: null,
        availableActions: ["proposals"],
        waiting: {
          proposalId: "before",
          proposedAt: "2026-12-01T00:00:00Z",
          proposedBySide: "LANDLORD",
          exclude: false,
          terms: { direction: "DEDUCT", amount: 150000, reason: "도배 비용" },
          availableActions: ["agree", "dispute"],
        },
      },
    ],
  })
  const onAction = vi.fn(async () => true)
  render(
    <RoomFinancials
      room={room}
      role="임차인"
      items={server.items}
      server={server}
      actions={[]}
      onAdd={() => {}}
      onAction={onAction}
      itemActionsOf={(item) =>
        httpAvailableActions.settlementItem(item, "임차인")
      }
      transferActionsOf={() => []}
    />,
  )
  fireEvent.click(screen.getByRole("button", { name: "아니에요 · 다른 안" }))
  fireEvent.change(screen.getByLabelText(/다른 안 금액/), {
    target: { value: "0" },
  })
  fireEvent.change(screen.getByLabelText("아닌 이유 · 필수"), {
    target: { value: "입주 때 이미 손상됐어요." },
  })
  fireEvent.click(screen.getByRole("button", { name: "제안·응답 남기기" }))
  await waitFor(() =>
    expect(onAction).toHaveBeenCalledWith(
      {
        path: "/api/settlement-items/wall/proposals",
        body: {
          direction: "DEDUCT",
          amount: 0,
          seenProposalId: "before",
          reason: "입주 때 이미 손상됐어요.",
          disputeReason: "입주 때 이미 손상됐어요.",
        },
      },
      expect.any(String),
      expect.any(Function),
    ),
  )
})
