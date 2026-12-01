import { expect, test, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import { type Repair, type Room } from "../src/data/demo"
import { createDemo } from "./support/demo"
import { RepairPayments } from "../src/features/payment/repair-payments"

// 홈 [수리 건에서 기록하기] → 수리 상세의 지불 기록 창 미리 채움(#772). 창을 여는지는 서버 availableActions만 정해요
const prefill = {
  from: "임대인" as const,
  to: "임차인" as const,
  amount: 30000,
}
const setup = (
  moneyServer: Repair["moneyServer"],
  onPrefillUsed: () => void = () => {},
) => {
  const demo = createDemo()
  const r: Repair = {
    ...structuredClone(demo.repairs[0]),
    payments: [],
    moneyServer,
  }
  const room = demo.rooms.find((x) => x.id === r.roomId) as Room
  render(
    <RepairPayments
      r={r}
      room={room}
      role="임차인"
      readOnly={false}
      actionsOf={() => []}
      correctionActionsOf={() => []}
      onAction={() => {}}
      prefill={prefill}
      onPrefillUsed={onPrefillUsed}
    />,
  )
}
const server = (actions: ("payments" | "proposals")[]) => ({
  actions,
  proposalActions: [],
  confirmedTotal: 0,
})

test("서버 수리비 칸을 받기 전(목록 값)에는 미리 채운 창을 열지 않고 버리지도 않아요", () => {
  const used = vi.fn()
  setup(undefined, used)
  expect(screen.queryByLabelText("금액 (원)")).toBeNull()
  expect(used).not.toHaveBeenCalled()
})

test("서버가 지불 기록을 허용하지 않으면 창을 열지 않고 미리 채움을 버려요(공유 중단·정산 등)", () => {
  const used = vi.fn()
  setup(server(["proposals"]), used)
  expect(screen.queryByLabelText("금액 (원)")).toBeNull()
  expect(used).toHaveBeenCalledTimes(1)
})

test("서버가 지불 기록을 허용하면 서버 금액으로 미리 채워 열어요", () => {
  setup(server(["payments"]))
  expect(
    (screen.getByLabelText("금액 (원)") as HTMLInputElement).value,
  ).toMatch(/30,?000/)
})
