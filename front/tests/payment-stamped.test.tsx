import { expect, test } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import { type Payment, type Repair, type Room } from "../src/data/demo"
import { createDemo } from "./support/demo"
import { RepairPayments } from "../src/features/payment/repair-payments"
import type { PaymentAction } from "../src/api/actions"

// 지불 카드가 서버의 도장(stamped)·다음 다시 요청 시각(nextRerequestAt → reaskedAt)을 쓰는지(#709 후속)
const setup = (patch: Partial<Payment>, actions: PaymentAction[]) => {
  const demo = createDemo()
  const payment: Payment = {
    id: "pay1",
    by: "임차인",
    payer: "임차인",
    payee: "업체",
    amount: 50000,
    paidOn: "2026-11-26",
    confirmed: false,
    version: 2,
    corrections: [],
    availableActions: actions,
    ...patch,
  }
  const r: Repair = {
    ...structuredClone(demo.repairs[0]),
    payments: [payment],
    moneyServer: { actions: [], proposalActions: [], confirmedTotal: 0 },
  }
  const room = demo.rooms.find((x) => x.id === r.roomId) as Room
  render(
    <RepairPayments
      r={r}
      room={room}
      role="임차인"
      readOnly={false}
      actionsOf={(p) => (p.availableActions ?? []) as PaymentAction[]}
      correctionActionsOf={() => []}
      onAction={() => {}}
    />,
  )
}
const openFix = () =>
  fireEvent.click(screen.getByRole("button", { name: "고치기" }))

test("보충 뒤 응답이 확인 전이어도 서버가 도장이라 하면 고치기는 확인 요청이고 사유가 필수예요", () => {
  setup({ stamped: true }, ["corrections"])
  openFix()
  expect(screen.getByRole("button", { name: "확인 요청" })).toBeTruthy()
  const reason = screen.getByLabelText(/왜 바꾸나요/) as HTMLTextAreaElement
  expect(reason.required).toBe(true)
  expect(screen.getByText(/왜 바꾸나요 · 필수/)).toBeTruthy()
})

test("서버가 도장 전이라 하면 고치기는 바로 바뀌고 사유는 선택이에요", () => {
  setup({ stamped: false }, ["corrections"])
  openFix()
  expect(screen.queryByRole("button", { name: "확인 요청" })).toBeNull()
  const reason = screen.getByLabelText(/왜 바꾸나요/) as HTMLTextAreaElement
  expect(reason.required).toBe(false)
  expect(screen.getByText(/왜 바꾸나요 · 선택/)).toBeTruthy()
})

const needMore = {
  disputes: [
    { by: "임대인" as const, reason: "영수증", at: "", kind: "보류" as const },
  ],
}

test("보충 뒤 다시 보류를 받았는데 7일 안이면(서버가 supplement를 안 줌) '○월 ○일 …부터 다시 요청할 수 있어요'를 한국 시각으로 보여요", () => {
  // 하루 전 보충 → 6일 뒤부터 다시 요청할 수 있어요
  const reaskedAt = new Date(Date.now() - 86_400_000).toISOString()
  setup({ stamped: true, reaskedAt, ...needMore }, [])
  const next = new Date(Date.parse(reaskedAt) + 7 * 86_400_000)
  const day = next.toLocaleDateString("ko-KR", {
    timeZone: "Asia/Seoul",
    month: "long",
    day: "numeric",
  })
  expect(
    screen.getByText(new RegExp(`^${day} .+부터 다시 요청할 수 있어요$`)),
  ).toBeTruthy()
  expect(
    screen.queryByRole("button", { name: "보충하고 다시 확인 요청" }),
  ).toBeNull()
})

test("7일이 지났으면 기다림 문구를 그리지 않아요", () => {
  const old = new Date(Date.now() - 8 * 86_400_000).toISOString()
  setup({ stamped: true, reaskedAt: old, ...needMore }, [])
  expect(screen.queryByText(/부터 다시 요청할 수 있어요/)).toBeNull()
})

test("상대가 남긴 지불에는 기다림 문구가 없어요", () => {
  const reaskedAt = new Date(Date.now() - 86_400_000).toISOString()
  setup({ by: "임대인", stamped: true, reaskedAt, ...needMore }, [])
  expect(screen.queryByText(/부터 다시 요청할 수 있어요/)).toBeNull()
})
